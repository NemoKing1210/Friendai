package dev.friendai.server.execution;

import dev.friendai.execution.TaskDisposition;
import dev.friendai.execution.TaskWorkResult;
import dev.friendai.execution.log.ExecutionTiming;
import dev.friendai.execution.log.TaskDiagnosticEpisode;
import dev.friendai.execution.log.TaskLogEvent;
import dev.friendai.execution.log.TaskLogEvents;
import dev.friendai.execution.log.TaskLogSpan;
import dev.friendai.execution.log.TaskSampleReason;
import dev.friendai.execution.tool.Caller;
import dev.friendai.features.creative.CreativeActionContext;
import dev.friendai.foundation.diagnostics.DiagnosticClock;
import dev.friendai.foundation.diagnostics.LogContext;
import dev.friendai.server.configuration.ServerSettings;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskPhase;
import dev.friendai.task.TaskProgress;
import dev.friendai.task.TaskProgressThrottle;
import dev.friendai.task.TaskStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.UnaryOperator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Owns one active task, its suspended queue task, and task-local lifecycle accounting. */
public final class ActiveTaskController {
    private static final Logger LOGGER = LoggerFactory.getLogger("friendai/task");

    public record ActiveTask(
            int id,
            long jobId,
            long planId,
            String toolName,
            Task task,
            Caller caller,
            boolean emit,
            boolean defaultActivity,
            boolean interrupt,
            int startActiveTick,
            CreativeActionContext creativeActionContext,
            boolean creativeSensitive,
            int timeoutSec,
            ServerSettings settings,
            dev.friendai.task.ProgressWatch progress,
            LogContext logContext,
            long execution,
            ExecutionTiming timing,
            TaskProgressThrottle progressThrottle,
            TaskDiagnosticEpisode episode,
            Spans spans) {}

    /** The bounded live-span state of one activation: depth, the next id and how many were truncated. */
    static final class Spans {
        int depth;
        long next = 1;
        int truncated;
    }

    /** One settled task; {@code crashed} marks a throw instead of a reported status. */
    public record Completion(
            ActiveTask active,
            TaskStatus status,
            TaskDisposition disposition,
            String summary,
            Optional<TaskWorkResult> workResult,
            boolean crashed) {
        public Completion {
            disposition = disposition == null
                    ? status == TaskStatus.SUCCESS ? TaskDisposition.SUCCESS : TaskDisposition.FAILED
                    : disposition;
            workResult = workResult == null ? Optional.empty() : workResult;
        }

        public Completion(
                ActiveTask active,
                TaskStatus status,
                TaskDisposition disposition,
                String summary,
                Optional<TaskWorkResult> workResult) {
            this(active, status, disposition, summary, workResult, false);
        }

        public Completion(ActiveTask active, TaskStatus status, String summary) {
            this(active, status, null, summary, Optional.empty(), false);
        }
    }

    /** A crash summary names the exception, not its arguments; its message part stays inside this bound. */
    static final int MAX_CRASH_MESSAGE_CHARS = 160;
    /** The raw message is scanned only up to this window, so a huge provider body cannot cost a crash a scan. */
    static final int MAX_CRASH_RAW_CHARS = 4096;
    /** The largest restored active budget a save may claim; a bigger number is a corrupt or hostile document. */
    public static final int MAX_RESTORED_ELAPSED_TICKS = 1_000_000;
    /** The longest restored activation timeout a save may claim. */
    public static final int MAX_RESTORED_TIMEOUT_SEC = 86_400;

    /** The most activations one body may keep parked at once; past it the oldest gives up its place. */
    public static final int MAX_PARKED = 8;

    /**
     * One activation that gave up the body: the task keeps its partial state, and this record keeps the active work
     * it had already spent, so a later resume continues its own budget rather than a fresh one.
     */
    public record Parked(ActiveTask task, int elapsedTicks, int parkActiveTick) {}

    private final IntSupplier timeoutSec;
    private UnaryOperator<String> redactor;
    private ActiveTask current;
    private final java.util.List<Parked> parked = new java.util.ArrayList<>();
    private int nextId = 1;
    private long nextExecution = 1;
    private int activeTicks;
    private Consumer<TaskLogEvent> diagnostics = event -> {};
    private final DiagnosticClock clock;

    public ActiveTaskController(IntSupplier timeoutSec) {
        this(timeoutSec, DiagnosticClock.system());
    }

    public ActiveTaskController(IntSupplier timeoutSec, DiagnosticClock clock) {
        this.timeoutSec = timeoutSec;
        this.clock = clock == null ? DiagnosticClock.system() : clock;
    }

    public int allocateId(boolean emitEvents) {
        return emitEvents ? nextId++ : 0;
    }

    /** A diagnostic execution identity for one activation, independent of the public task id. */
    public long allocateExecution() {
        return nextExecution++;
    }

    /** Installs the structured lifecycle publisher; the default drops nothing and logs nothing by itself. */
    public void setDiagnostics(Consumer<TaskLogEvent> diagnostics) {
        this.diagnostics = diagnostics == null ? event -> {} : diagnostics;
    }

    /**
     * Installs the diagnostics redactor applied to a crash message. The owning session supplies the gateway's redactor,
     * so the summary that reaches a prompt or a player is masked; null leaves the text unchanged. The summary never
     * carries a stack, and redaction happens before the message is shortened.
     */
    public void setRedactor(UnaryOperator<String> redactor) {
        this.redactor = redactor;
    }

    /** Starts a task whose prior runner policy has already settled any active task. */
    public int start(Task task, TaskStartContext start) {
        return start(task, start, 0, 0);
    }

    public int start(Task task, TaskStartContext start, int elapsedActiveTicks) {
        return start(task, start, elapsedActiveTicks, 0);
    }

    /**
     * Starts a task that already spent part of its active budget before a reload. The remaining budget is the saved
     * activation's own timeout minus what it spent, so an unchanged save can never reset the clock; the stall watch
     * starts from the restored tick rather than from scratch.
     */
    public int start(Task task, TaskStartContext start, int elapsedActiveTicks, int restoredTimeoutSec) {
        int id = start.id();
        long execution = allocateExecution();
        int startTick = activeTicks - Math.max(0, Math.min(MAX_RESTORED_ELAPSED_TICKS, elapsedActiveTicks));
        int timeout =
                restoredTimeoutSec > 0 ? Math.min(restoredTimeoutSec, MAX_RESTORED_TIMEOUT_SEC) : timeoutSec.getAsInt();
        LogContext logContext = start.logContext().withExecution(execution, id, start.planId(), start.jobId());
        ExecutionTiming timing = ExecutionTiming.started(clock);
        TaskProgressThrottle progressThrottle = new TaskProgressThrottle();
        TaskDiagnosticEpisode episode = new TaskDiagnosticEpisode();
        Spans spans = new Spans();
        ActiveTask active = new ActiveTask(
                id,
                start.jobId(),
                start.planId(),
                start.toolName(),
                task,
                start.caller(),
                start.emitEvents(),
                start.defaultActivity(),
                start.interrupt(),
                startTick,
                start.creativeActionContext(),
                start.creativeSensitive(),
                timeout,
                start.settings(),
                new dev.friendai.task.ProgressWatch(startTick),
                logContext,
                execution,
                timing,
                progressThrottle,
                episode,
                spans);
        current = active;
        diagnostics.accept(
                TaskLogEvents.startEvent(logContext, start.toolName(), java.util.Map.of("origin", start.origin())));
        try {
            task.start(context(start.taskContext(), active));
        } catch (RuntimeException e) {
            if (current == active) current = null;
            diagnostics.accept(TaskLogEvents.finishEvent(
                    logContext, start.toolName(), "failed", -1L, java.util.Map.of("reason", "start_failed")));
            release(task, context(start.taskContext(), active), "failed to start");
            throw e;
        }
        return active.id();
    }

    /** Ticks the current task and returns a terminal result after clearing its ownership. */
    public Optional<Completion> tick(TaskContext activeContext) {
        ActiveTask active = current;
        if (active == null) return Optional.empty();
        if (activeContext.logContext() != active.logContext()) activeContext = context(activeContext, active);
        // A restored activation whose budget was already spent must not run one more mutating tick: check the
        // timeout before ticking, not only after, so an effect cannot repeat on the tick that then times it out.
        if (active.startActiveTick() < 0
                && active.task().hasTimeout()
                && activeTicks - active.startActiveTick() >= active.timeoutSec() * 20) {
            safeStop(active.task(), activeContext, "timed out");
            if (current != active) return Optional.empty();
            return Optional.of(new Completion(
                    active, TaskStatus.FAILED, TaskDisposition.TIMED_OUT, "timed out", Optional.empty()));
        }
        activeTicks++;
        TaskStatus status;
        TaskDisposition disposition = null;
        String summary = null;
        boolean crashed = false;
        long processingStart = clock.nanoTime();
        try {
            status = active.task().tick(activeContext);
        } catch (RuntimeException e) {
            LOGGER.warn(
                    "Task {} ({}) crashed at active tick {}",
                    active.toolName(),
                    active.task().type(),
                    activeTicks,
                    e);
            status = TaskStatus.FAILED;
            summary = crashSummary(e);
            crashed = true;
        }
        active.timing().onTick(clock.nanoTime() - processingStart);
        if (current != active) return Optional.empty();
        if (status == TaskStatus.RUNNING) {
            int stallTicks = Math.max(20, active.timeoutSec() * 10);
            // A broken optional hook must not abort the runner tick: the same guarded reads the debug view uses give
            // safe fallbacks, so one bad task cannot stop every other system on this tick.
            long stamp = guarded(active.task()::progressStamp, 0L);
            int waitingTicks = guarded(active.task()::waitingTicks, -1);
            int waitingLimitTicks = guarded(active.task()::waitingLimitTicks, 0);
            dev.friendai.task.ProgressWatch.Status progress =
                    active.progress().observe(stamp, waitingTicks, waitingLimitTicks, activeTicks, stallTicks);
            if (progress == dev.friendai.task.ProgressWatch.Status.STALLED) {
                String detail = phaseOf(active);
                // A declared wait that ran past its own deadline has a reason; reporting it as a silent stall would
                // name the wrong cause and claim no time had passed.
                boolean waitExpired = waitingTicks >= 0 && waitingLimitTicks > 0 && waitingTicks > waitingLimitTicks;
                if (current != active) return Optional.empty();
                diagnostics.accept(TaskLogEvents.snapshotEvent(
                        active.logContext(),
                        active.toolName(),
                        TaskSampleReason.STALLED.wire(),
                        snapshotFacts(active, stallTicks, stamp, detail)));
                safeStop(active.task(), activeContext, waitExpired ? "timed out" : "no progress");
                if (current != active) return Optional.empty();
                status = TaskStatus.FAILED;
                if (waitExpired) {
                    disposition = TaskDisposition.TIMED_OUT;
                }
                summary = waitExpired
                        ? "waited " + Math.max(1, waitingTicks / 20) + "s, past the "
                                + Math.max(1, waitingLimitTicks / 20) + "s it allowed: " + detail
                        : "no progress for " + Math.max(1, stallTicks / 20) + "s: " + detail;
            } else {
                reportRunningState(active, stamp, waitingTicks, waitingLimitTicks);
                if (current != active) return Optional.empty();
            }
        }

        if (status == TaskStatus.RUNNING
                && active.task().hasTimeout()
                && activeTicks - active.startActiveTick() > active.timeoutSec() * 20) {
            safeStop(active.task(), activeContext, "timed out");
            if (current != active) return Optional.empty();
            status = TaskStatus.FAILED;
            disposition = TaskDisposition.TIMED_OUT;
            summary = "timed out";
        }
        if (status == TaskStatus.RUNNING) return Optional.empty();
        if (disposition == null)
            disposition = status == TaskStatus.SUCCESS ? TaskDisposition.SUCCESS : TaskDisposition.FAILED;
        if (summary == null) summary = guarded(active.task()::resultSummary, "");
        Optional<TaskWorkResult> workResult = captureWorkResult(active.task());
        ExecutionTiming.Snapshot measured = active.timing().snapshot();
        diagnostics.accept(TaskLogEvents.finishEvent(
                active.logContext(),
                active.toolName(),
                disposition.name().toLowerCase(Locale.ROOT),
                measured.wallMs(),
                terminalFacts(active, measured, summary, workResult)));
        current = null;
        release(active.task(), activeContext, "terminal");
        return Optional.of(new Completion(active, status, disposition, summary, workResult, crashed));
    }

    /** Stops the current task and returns its metadata for queue settlement and event publication. */
    public Optional<ActiveTask> stop(StopRequest request, TaskContext taskContext) {
        ActiveTask active = current;
        if (active == null) return Optional.empty();
        Optional<TaskWorkResult> workResult = captureWorkResult(active.task());
        diagnostics.accept(TaskLogEvents.cancelEvent(
                active.logContext(),
                active.toolName(),
                request.reason(),
                active.timing().elapsedMs(),
                terminalFacts(active, active.timing().snapshot(), request.reason(), workResult)));
        current = null;
        safeStop(active.task(), context(taskContext, active), request.reason());
        return Optional.of(active);
    }

    /** Settles a plan-deadline timeout as a terminal failure instead of reporting an owner cancellation. */
    public Optional<Completion> timeout(StopRequest request, TaskContext taskContext) {
        ActiveTask active = current;
        if (active == null) return Optional.empty();
        current = null;
        return Optional.of(timeOut(active, request, taskContext));
    }

    /** Times out one parked activation by its job, leaving every other parked activation in place. */
    Completion timeoutFrozen(long jobId, StopRequest request, TaskContext taskContext) {
        Parked entry = takeParked(jobId);
        return entry == null ? null : timeOut(entry.task(), request, taskContext);
    }

    private Completion timeOut(ActiveTask active, StopRequest request, TaskContext taskContext) {
        TaskContext activeContext = context(taskContext, active);
        Optional<TaskWorkResult> workResult = captureWorkResult(active.task());
        safeStop(active.task(), activeContext, request.reason());
        String summary = request.reason();
        ExecutionTiming.Snapshot measured = active.timing().snapshot();
        diagnostics.accept(TaskLogEvents.finishEvent(
                active.logContext(),
                active.toolName(),
                TaskDisposition.TIMED_OUT.name().toLowerCase(Locale.ROOT),
                measured.wallMs(),
                terminalFacts(active, measured, summary, workResult)));
        release(active.task(), activeContext, "timed out");
        return new Completion(active, TaskStatus.FAILED, TaskDisposition.TIMED_OUT, summary, workResult);
    }

    /** Stops one parked activation by its job, leaving every other parked activation in place. */
    public Optional<ActiveTask> stopFrozen(long jobId, StopRequest request, TaskContext taskContext) {
        Parked entry = takeParked(jobId);
        if (entry == null) return Optional.empty();
        ActiveTask active = entry.task();
        Optional<TaskWorkResult> workResult = captureWorkResult(active.task());
        diagnostics.accept(TaskLogEvents.cancelEvent(
                active.logContext(),
                active.toolName(),
                request.reason(),
                active.timing().elapsedMs(),
                terminalFacts(active, active.timing().snapshot(), request.reason(), workResult)));
        safeStop(active.task(), context(taskContext, active), request.reason());
        return Optional.of(active);
    }

    /** Stops an activation evicted by a parking overflow; the caller settles or requeues its job. */
    public void stopEvicted(Parked entry, StopRequest request, TaskContext taskContext) {
        if (entry == null) return;
        ActiveTask active = entry.task();
        Optional<TaskWorkResult> workResult = captureWorkResult(active.task());
        diagnostics.accept(TaskLogEvents.cancelEvent(
                active.logContext(),
                active.toolName(),
                request.reason(),
                active.timing().elapsedMs(),
                terminalFacts(active, active.timing().snapshot(), request.reason(), workResult)));
        safeStop(active.task(), context(taskContext, active), request.reason());
    }

    /**
     * Parks the current activation: it gives up the body, keeps its task state and the active work it has already
     * spent, and waits for its own job to be resumed. Parking never replaces an activation that is already parked, so
     * two held jobs interrupted by unrelated work each come back with their own checkpoint and budget.
     */
    public List<Parked> parkCurrent() {
        if (current == null) return List.of();
        diagnostics.accept(TaskLogEvents.holdEvent(current.logContext(), current.toolName()));
        parked.removeIf(entry -> entry.task().jobId() == current.jobId() && current.jobId() > 0);
        parked.add(new Parked(current, Math.max(0, activeTicks - current.startActiveTick()), activeTicks));
        List<Parked> evicted = new ArrayList<>();
        while (parked.size() > MAX_PARKED) {
            // The coordinator settles and requeues each evicted activation's still-RUNNING job.
            evicted.add(parked.removeFirst());
        }
        current = null;
        return List.copyOf(evicted);
    }

    /** Removes and returns the most recently parked activation; a resume prefers it because it lost the body last. */
    public Parked takeFrozen() {
        return parked.isEmpty() ? null : parked.removeLast();
    }

    /** Removes and returns the parked activation of one job, if any. */
    public Parked takeFrozen(long jobId) {
        Parked entry = takeParked(jobId);
        return entry;
    }

    private Parked takeParked(long jobId) {
        for (int at = 0; at < parked.size(); at++) {
            if (parked.get(at).task().jobId() == jobId) return parked.remove(at);
        }
        return null;
    }

    /** Resumes a parked activation with the active budget it had already spent. */
    public void resumeFrozen(Parked entry) {
        if (entry == null) return;
        ActiveTask active = entry.task();
        int spent = Math.max(0, entry.elapsedTicks());
        // ProgressWatch lives in this controller's activeTicks frame: skip every tick that ran while parked,
        // including other activations' work, so the resumed stall window starts exactly where the task paused.
        int pausedTicks = Math.max(0, activeTicks - entry.parkActiveTick());
        active.progress().rebase(pausedTicks);
        current = new ActiveTask(
                active.id(),
                active.jobId(),
                active.planId(),
                active.toolName(),
                active.task(),
                active.caller(),
                active.emit(),
                false,
                false,
                activeTicks - spent,
                active.creativeActionContext(),
                active.creativeSensitive(),
                active.timeoutSec(),
                active.settings(),
                active.progress(),
                active.logContext(),
                active.execution(),
                active.timing(),
                active.progressThrottle(),
                active.episode(),
                active.spans());
        diagnostics.accept(TaskLogEvents.resumeEvent(active.logContext(), active.toolName()));
    }

    /** Drops every parked activation. */
    public void clearFrozen() {
        parked.clear();
    }

    /** Drops one parked activation by its job. */
    public void clearFrozen(long jobId) {
        takeParked(jobId);
    }

    /** One runner tick observed under an explicit hold; it does not advance any parked activation's work. */
    public void recordHoldTick() {
        if (current != null) current.timing().onHoldTick();
        for (Parked entry : parked) entry.task().timing().onHoldTick();
    }

    public void reset() {
        current = null;
        clearFrozen();
        activeTicks = 0;
    }

    public Optional<Task> current() {
        return Optional.ofNullable(current).map(ActiveTask::task);
    }

    public ActiveTask currentActive() {
        return current;
    }

    /** The most recently parked activation, the one a resume prefers; null when none is parked. */
    public ActiveTask frozenActive() {
        return parked.isEmpty() ? null : parked.getLast().task();
    }

    /** Every parked activation, oldest first. */
    public java.util.List<Parked> allParked() {
        return java.util.List.copyOf(parked);
    }

    /** The parked activation of one job, if any. */
    public Parked parkedFor(long jobId) {
        for (Parked entry : parked) if (entry.task().jobId() == jobId) return entry;
        return null;
    }

    /**
     * The active ticks the current activation has already spent, or the most recently parked activation's own count.
     * Pending and suspended time is not active work, so it never appears here.
     */
    public int elapsedActiveTicks() {
        if (current != null) return Math.max(0, activeTicks - current.startActiveTick());
        return parked.isEmpty() ? 0 : parked.getLast().elapsedTicks();
    }

    /** The timeout the current or most recently parked activation was started under, or zero when none is running. */
    public int activeTimeoutSec() {
        ActiveTask active = current != null ? current : frozenActive();
        return active == null ? 0 : active.timeoutSec();
    }

    public int activeTicks() {
        return activeTicks;
    }

    /** The live span depth one activation may open; deeper activity becomes counted opaque detail. */
    public static final int MAX_SPAN_DEPTH = 8;

    /** Opens a nested span for the current activation, or a detached one when depth is exhausted. */
    public TaskLogSpan beginSpan(LogContext parent, String operation, String reason, Map<String, String> facts) {
        ActiveTask active = current;
        if (active == null) return TaskLogSpan.none(operation);
        Spans spans = active.spans();
        if (spans.depth >= MAX_SPAN_DEPTH) {
            spans.truncated++;
            return TaskLogSpan.none(operation);
        }
        long spanId = spans.next++;
        spans.depth++;
        LogContext base = parent == null ? LogContext.NONE : parent;
        LogContext child = base.withSpan(spanId, base.span(), 0L);
        TaskLogSpan.Sink sink = new TaskLogSpan.Sink() {
            @Override
            public void start(TaskLogSpan span) {
                diagnostics.accept(
                        TaskLogEvents.spanStart(span.context(), span.operation(), span.reason(), span.startFacts()));
            }

            @Override
            public void end(TaskLogSpan span, String status, String reasonText, Map<String, String> endFacts) {
                spans.depth = Math.max(0, spans.depth - 1);
                diagnostics.accept(
                        TaskLogEvents.spanEnd(span.context(), span.operation(), status, reasonText, endFacts));
            }
        };
        return new TaskLogSpan(child, operation, reason, facts, sink).start();
    }

    /** Publishes one decision fact for the current activation; called on transitions, not every tick. */
    public boolean reportDecision(String event, String reason, Map<String, String> facts) {
        ActiveTask active = current;
        if (active == null || event == null || event.isBlank()) return false;
        diagnostics.accept(TaskLogEvents.decisionEvent(active.logContext(), event, active.toolName(), reason, facts));
        return true;
    }

    /** Publishes a throttled phase fact for the current activation; false when it says nothing new. */
    public boolean reportPhase(TaskPhase phase, int percent, String reason, String detail, long stamp) {
        ActiveTask active = current;
        if (active == null || phase == null) return false;
        TaskProgress event = active.progressThrottle()
                .observe(active.id(), active.toolName(), phase, percent, detail, stamp, (int)
                        Math.min(Integer.MAX_VALUE, active.timing().activeTicks()));
        if (event == null) return false;
        diagnostics.accept(TaskLogEvents.phaseEvent(
                active.logContext(), active.toolName(), event.phase(), event.percent(), reason, event.detail()));
        return true;
    }

    private void reportRunningState(ActiveTask active, long stamp, int waitingTicks, int waitingLimitTicks) {
        int localTick = (int) Math.min(Integer.MAX_VALUE, active.timing().activeTicks());
        boolean waiting = waitingTicks >= 0;
        TaskPhase phase = waiting ? TaskPhase.WAITING : TaskPhase.PROGRESS;
        String label = waiting ? TaskSampleReason.WAITING.wire() : TaskSampleReason.RUNNING.wire();
        boolean phaseDue = active.progressThrottle().due(active.id(), phase, stamp, localTick);
        boolean sampleDue = active.episode().sample(localTick, stamp, waiting, label);
        if (!phaseDue && !sampleDue) return;
        String detail = phaseOf(active);
        if (current != active) return;
        Map<String, String> facts = Map.of(
                "waitingTicks", Integer.toString(waitingTicks),
                "waitingLimitTicks", Integer.toString(waitingLimitTicks),
                "stamp", Long.toString(stamp));
        if (phaseDue) {
            active.progressThrottle().observe(active.id(), active.toolName(), phase, -1, detail, stamp, localTick);
        }
        if (!phaseDue) active.progressThrottle().recordSample(localTick);
        TaskLogEvent event = TaskLogEvents.phaseEvent(
                active.logContext(),
                active.toolName(),
                phase,
                -1,
                phaseDue ? label : waiting ? TaskSampleReason.WAITING.wire() : TaskSampleReason.SAMPLE.wire(),
                detail,
                facts);
        if (!phaseDue && waiting) {
            event = new TaskLogEvent(
                    event.context(),
                    event.parent(),
                    dev.friendai.foundation.diagnostics.LogEvents.TASK_PROGRESS,
                    event.tool(),
                    event.status(),
                    event.durationMs(),
                    event.facts());
        }
        diagnostics.accept(event);
    }

    private static Map<String, String> terminalFacts(
            ActiveTask active, ExecutionTiming.Snapshot measured, String summary, Optional<TaskWorkResult> workResult) {
        Map<String, String> facts = new java.util.LinkedHashMap<>();
        facts.put("activeTicks", Long.toString(measured.activeTicks()));
        facts.put("heldTicks", Long.toString(measured.heldTicks()));
        facts.put("tickNanos", Long.toString(measured.tickNanos()));
        facts.put("summary", summary == null ? "" : summary);
        int firstProgress = active.episode().firstProgressTick();
        if (firstProgress >= 0) {
            facts.put("firstProgressTicks", Integer.toString(firstProgress));
        }
        int endTick = (int) measured.activeTicks();
        facts.put("longestNoProgressTicks", Integer.toString(active.episode().longestNoProgressTicks(endTick)));
        workResult.ifPresent(result -> facts.put("workResult", result.compact()));
        if (active.spans().truncated > 0) {
            facts.put("truncatedSpans", Integer.toString(active.spans().truncated));
        }
        return facts;
    }

    /** One optional hook read with a safe fallback; a throwing hook is logged once and never escapes the tick. */
    private static <T> T guarded(java.util.function.Supplier<T> hook, T fallback) {
        try {
            T value = hook.get();
            return value == null ? fallback : value;
        } catch (RuntimeException failure) {
            LOGGER.warn("Task hook {} failed", failure.getClass().getSimpleName());
            return fallback;
        }
    }

    private static Optional<TaskWorkResult> captureWorkResult(Task task) {
        try {
            Optional<TaskWorkResult> result = task.workResult();
            return result == null ? Optional.empty() : result;
        } catch (RuntimeException failure) {
            LOGGER.warn(
                    "Task {} failed to provide its work result ({})",
                    task.type(),
                    failure.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    /** Everything a pre-stop snapshot needs, collected before a stop/cleanup can clear the task. */
    private java.util.Map<String, String> snapshotFacts(ActiveTask active, int stallTicks, long stamp, String detail) {
        ExecutionTiming.Snapshot measured = active.timing().snapshot();
        java.util.Map<String, String> facts = new java.util.LinkedHashMap<>();
        facts.put("reason", "stalled");
        facts.put("phase", detail);
        facts.put("ticksSinceChange", Integer.toString(active.progress().ticksSinceChange(activeTicks)));
        facts.put("activeTicks", Long.toString(measured.activeTicks()));
        facts.put("heldTicks", Long.toString(measured.heldTicks()));
        facts.put("tickNanos", Long.toString(measured.tickNanos()));
        facts.put("stallTicks", Integer.toString(stallTicks));
        facts.put("timeoutSec", Integer.toString(active.timeoutSec()));
        facts.put("stamp", Long.toString(stamp));
        return facts;
    }

    private static String phaseOf(ActiveTask active) {
        // Both are optional diagnostics hooks; a broken one must degrade to an empty phase, not end the tick.
        String phase = guarded(active.task()::debugStatus, "");
        if (phase.isBlank()) phase = guarded(active.task()::describe, "");
        return phase;
    }

    private TaskContext context(TaskContext base, ActiveTask active) {
        return new TaskContext(
                base.companion(),
                base.level(),
                base.execution(),
                active.creativeActionContext(),
                active.settings(),
                active.logContext(),
                base.structureBuilder());
    }

    /**
     * The exception a task threw, named and with its masked message; never a stack, an argument list or a path. The
     * package-private shape is shared with the restore and activation paths so one failure phrase has one form.
     */
    String crashSummary(RuntimeException crash) {
        String type = crash.getClass().getSimpleName();
        if (type.isBlank()) type = crash.getClass().getName();
        String detail;
        try {
            detail = crashDetail(crash.getMessage(), redactor);
        } catch (RuntimeException redactionFailed) {
            // The crash handler must not throw; a failing redactor degrades to the class alone.
            detail = "no message";
        }
        return "task crashed: " + type + ": " + detail;
    }

    /**
     * A message that is safe to show: bounded before the regex runs, masked before whitespace is collapsed (a
     * configured secret may contain a line break), then cut to one prompt-sized line.
     */
    private static String crashDetail(String message, UnaryOperator<String> redactor) {
        if (message == null) return "no message";
        String window = bound(message, MAX_CRASH_RAW_CHARS);
        if (window.isBlank()) return "no message";
        String masked = redactor == null ? window : redactor.apply(window);
        String single = masked.strip().replaceAll("\\s+", " ");
        return single.isBlank() ? "no message" : bound(single, MAX_CRASH_MESSAGE_CHARS);
    }

    /** Cuts on a code-point boundary so an emoji or another surrogate pair is never left half-written. */
    private static String bound(String text, int maxCodePoints) {
        if (text.codePointCount(0, text.length()) <= maxCodePoints) return text;
        return text.substring(0, text.offsetByCodePoints(0, maxCodePoints));
    }

    private void safeStop(Task task, TaskContext taskContext, String reason) {
        try {
            task.stop(taskContext);
        } catch (RuntimeException e) {
            LOGGER.warn("Task {} failed to stop ({})", task.type(), reason, e);
        }
    }

    private void release(Task task, TaskContext taskContext, String when) {
        try {
            task.onTerminal(taskContext);
        } catch (RuntimeException e) {
            LOGGER.warn("Task {} failed terminal cleanup ({})", task.type(), when, e);
        }
    }
}
