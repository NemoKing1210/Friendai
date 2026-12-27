package dev.friendai.agent.plan;

import dev.friendai.agent.llm.RequestTelemetry;
import dev.friendai.agent.llm.model.LlmException;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.agent.turn.LlmGateway;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * Drafts a bounded plan in one provider request. A rejected reply is final; only a transient transport fault that
 * still fits before the planner's deadline is re-sent. No tools execute on this worker thread.
 */
public final class LlmPlanner implements Planner {
    /**
     * One durable outcome of a consultation. {@code requestId} ties every record of one consultation together, so a
     * start, a timeout warning and the terminal attempt are counted as a single request.
     */
    public record Event(
            int attempt,
            String reply,
            PlanFailure failure,
            String disposition,
            long durationMs,
            Usage usage,
            long requestId) {
        public Event(int attempt, String reply, PlanFailure failure, String disposition) {
            this(attempt, reply, failure, disposition, -1L, null, 0L);
        }
    }

    /**
     * A lifecycle fact of one consultation that is not its outcome: when its send started and when a long wait was
     * worth warning about. It never carries a plan body or provider message.
     */
    public record Signal(
            long requestId,
            int attempt,
            String stage,
            int promptChars,
            String model,
            long deadlineMs,
            long elapsedMs) {}

    /** The stages a {@link Signal} can carry; a terminal outcome stays an {@link Event}. */
    public static final String STAGE_START = "start";

    public static final String STAGE_TIMEOUT_WARNING = "timeout-warning";

    /**
     * The pause before the next send of a transient provider fault: the configured attempts bound the transport
     * re-sends, and the model can always carry on without a plan.
     */
    private static final long TRANSPORT_RETRY_MILLIS = 250L;

    /**
     * The compact planner output room: the prompt asks for under 2000 tokens and one bounded stage, so the provider
     * is not offered the full chat reply budget.
     */
    private static final int OUTPUT_MULTIPLIER = 1;

    /** A long wait warns at half the deadline, bounded so a short timeout still warns usefully and a long one soon. */
    private static final long WARN_MIN_MILLIS = 500L;

    private static final long WARN_MAX_MILLIS = 30_000L;

    private final Supplier<LlmGateway> gateway;
    private final UnaryOperator<String> redact;
    private final int timeoutSec, maxSteps, maxArgs, maxTotal, attempts;
    private final Consumer<Event> observer;
    private final Consumer<Signal> signals;
    /**
     * One process-wide consultation identity source: the adapter builds a fresh planner for every request, so a
     * per-instance counter restarted at the same value and two overlapping consultations became indistinguishable.
     */
    private static final java.util.concurrent.atomic.AtomicLong NEXT_REQUEST_ID =
            new java.util.concurrent.atomic.AtomicLong(1_000_000L);

    public LlmPlanner(
            Supplier<LlmGateway> gateway,
            UnaryOperator<String> redact,
            int timeoutSec,
            int maxSteps,
            int maxArgs,
            int maxTotal) {
        this(gateway, redact, timeoutSec, maxSteps, maxArgs, maxTotal, 2, event -> {}, signal -> {});
    }

    public LlmPlanner(
            Supplier<LlmGateway> gateway,
            UnaryOperator<String> redact,
            int timeoutSec,
            int maxSteps,
            int maxArgs,
            int maxTotal,
            int attempts,
            Consumer<Event> observer) {
        this(gateway, redact, timeoutSec, maxSteps, maxArgs, maxTotal, attempts, observer, signal -> {});
    }

    /**
     * @param observer receives the terminal outcome of every consultation
     * @param signals receives its start and a bounded long-wait warning, so a send in flight is visible before it
     *     finishes; both callbacks are diagnostic only and can never change the plan
     */
    public LlmPlanner(
            Supplier<LlmGateway> gateway,
            UnaryOperator<String> redact,
            int timeoutSec,
            int maxSteps,
            int maxArgs,
            int maxTotal,
            int attempts,
            Consumer<Event> observer,
            Consumer<Signal> signals) {
        this.gateway = gateway;
        this.redact = redact;
        this.timeoutSec = timeoutSec;
        this.maxSteps = maxSteps;
        this.maxArgs = maxArgs;
        this.maxTotal = maxTotal;
        this.attempts = Math.clamp(attempts, 1, 4);
        this.observer = observer;
        this.signals = signals == null ? signal -> {} : signals;
    }

    @Override
    public CompletableFuture<PlanProposal> propose(PlannerInput input) {
        return propose(input, () -> false);
    }

    @Override
    public CompletableFuture<PlanProposal> propose(PlannerInput input, BooleanSupplier cancelled) {
        var consultation = new Consultation(input, cancelled);
        consultation.attempt(1);
        return consultation.result;
    }

    private final class Consultation {
        private final PlannerInput input;
        private final BooleanSupplier cancelled;
        private final String system;
        private final List<Message> messages;
        private final CompletableFuture<PlanProposal> result = new CompletableFuture<>();
        /** The id every record of this consultation carries, so a start and its terminal can be paired. */
        private final long requestId = NEXT_REQUEST_ID.incrementAndGet();
        /** The provider future or retry timer. Handoff and cancellation share this consultation's monitor. */
        private CompletableFuture<?> pending;

        private long attemptStartedNanos;

        /** The one long-wait timer of this consultation; cancelled when either the answer or the stop arrives. */
        private CompletableFuture<?> warning;

        /** Whether the one long-wait warning of this consultation was emitted, so a slow send warns only once. */
        private boolean warned = false;

        /** Whether a terminal record was emitted, so cancellation and a late answer cannot both close it. */
        private boolean closed = false;

        /** The counter of the last send, so a cancellation knows which attempt to report. */
        private int attemptNumber;

        /** Whether this consultation already spent its one bounded repair, so a rejected repair is final. */
        private boolean repaired;

        /** Whether the current send is the corrective one, so a transport retry resends the corrective messages. */
        private boolean correctingSend;

        /** The corrective messages of a repair, kept for a transport retry of that same send. */
        private List<Message> lastCorrective = List.of();

        /** The number of characters this consultation sends; it never changes across a retry. */
        private final int promptChars;

        /** When the consultation started, so a long-wait warning is anchored to the whole deadline, not one send. */
        private final long startedNanos = System.nanoTime();

        /**
         * One deadline for the whole consultation: a re-send spends what is left of it instead of getting a fresh
         * window, so {@code plannerTimeoutSec} bounds the wait the owner actually sees.
         */
        private final long deadlineNanos = startedNanos + TimeUnit.SECONDS.toNanos(timeoutSec);

        private Consultation(PlannerInput input, BooleanSupplier cancelled) {
            this.input = input;
            this.cancelled = cancelled;
            this.system = redact.apply(PlannerPrompt.system(input));
            String user = PlannerPrompt.user(input, redact);
            this.messages = List.of(Message.user(user));
            this.promptChars = system.length() + user.length();
            result.whenComplete((ignored, error) -> {
                if (result.isCancelled()) {
                    // A stopped turn cancels the caller's future directly: close the consultation with its own record
                    // here, because no provider callback will run for a request that never answers.
                    cancelPending();
                    cancel(Math.max(1, attemptNumber));
                }
            });
        }

        private synchronized void cancelPending() {
            if (pending != null) pending.cancel(true);
        }

        private void attempt(int number) {
            correctingSend = false;
            lastCorrective = List.of();
            long remainingNanos = deadlineNanos - System.nanoTime();
            if (remainingNanos <= 0L) {
                failTimeout(number, "the planner deadline had already passed");
                return;
            }
            CompletableFuture<LlmResponse> request;
            try {
                synchronized (this) {
                    if (result.isDone() || cancelledAt(number)) return;
                    attemptStartedNanos = System.nanoTime();
                    attemptNumber = number;
                    LlmGateway active = gateway.get();
                    RequestTelemetry telemetry = new RequestTelemetry(
                            requestId, 0L, number, attempt -> {}, "planner", active.providerName(), active.modelName());
                    signal(new Signal(
                            requestId, number, STAGE_START, promptChars, active.modelName(), deadlineEpochMs(), -1L));
                    request = Objects.requireNonNull(active.completeJson(
                            system, messages, OUTPUT_MULTIPLIER, PlannerParser.MAX_REPLY_TOKENS, telemetry));
                    pending = request;
                }
            } catch (RuntimeException error) {
                transportFailed(error, number);
                return;
            }
            scheduleWarning();
            // A deadline on the source future would settle it before cancellation could reach the exchange.
            request.copy().orTimeout(remainingNanos, TimeUnit.NANOSECONDS).whenComplete((response, error) -> {
                Throwable cause = PlanFailure.unwrap(error);
                if (cause instanceof TimeoutException) request.cancel(true);
                if (result.isDone() || closed) return;
                if (error != null || response == null) {
                    transportFailed(cause == null ? new IllegalStateException() : cause, number);
                    return;
                }
                try {
                    finish(response, number);
                } catch (RuntimeException failure) {
                    transportFailed(failure, number);
                }
            });
        }

        /**
         * One bounded warning while an answer is still outstanding, so an in-flight consultation is observable well
         * before its hard deadline. It is anchored to a fixed point in the whole consultation, so a retry cannot push
         * it past the deadline; it never ends the consultation, and cancellation or an answer cancels the timer.
         */
        private void scheduleWarning() {
            long warnAt = startedNanos
                    + Math.clamp(
                            TimeUnit.SECONDS.toNanos(timeoutSec) / 2,
                            TimeUnit.MILLISECONDS.toNanos(WARN_MIN_MILLIS),
                            TimeUnit.MILLISECONDS.toNanos(WARN_MAX_MILLIS));
            long delay = Math.max(0L, warnAt - System.nanoTime());
            CompletableFuture<Void> timer = new CompletableFuture<>();
            CompletableFuture<?> previous;
            synchronized (this) {
                if (result.isDone() || closed || warned) return;
                previous = warning;
                warning = timer;
            }
            if (previous != null) previous.cancel(false);
            timer.completeOnTimeout(null, delay, TimeUnit.NANOSECONDS).thenRun(() -> {
                synchronized (this) {
                    if (result.isDone() || closed || warned) return;
                    warned = true;
                }
                signal(new Signal(
                        requestId,
                        attemptNumber,
                        STAGE_TIMEOUT_WARNING,
                        promptChars,
                        "",
                        deadlineEpochMs(),
                        elapsedMs()));
            });
        }

        /** The consultation deadline as a millisecond epoch timestamp, matching the other durable log times. */
        private long deadlineEpochMs() {
            long remainingNanos = Math.max(0L, deadlineNanos - System.nanoTime());
            return System.currentTimeMillis() + TimeUnit.NANOSECONDS.toMillis(remainingNanos);
        }

        private void finish(LlmResponse response, int number) {
            PlanFailure failure;
            PlannerParser.Parsed parsed = null;
            int outputTokens = response.usage() == null ? 0 : response.usage().outputTokens();
            if (response.stopReason() == StopReason.MAX_TOKENS) {
                failure =
                        new PlanFailure(PlanFailure.Code.TRUNCATED, "reply was cut at the output token limit", number);
            } else if (outputTokens > PlannerParser.MAX_REPLY_TOKENS) {
                failure = new PlanFailure(
                        PlanFailure.Code.TOO_LARGE,
                        "reply used " + outputTokens + " output tokens; limit " + PlannerParser.MAX_REPLY_TOKENS
                                + "; return the smallest next stage",
                        number);
            } else {
                parsed = PlannerParser.parse(
                        response.text(),
                        input.schemas(),
                        input.normalizers(),
                        input.allTools(),
                        maxSteps,
                        maxArgs,
                        maxTotal,
                        input.shape());
                failure = parsed.ok() ? null : parsed.failure().atAttempt(number);
            }
            String clean = cap(redact.apply(response.text()), 8192);
            long durationMs = durationMs();
            if (failure == null) {
                closeQuietly();
                emit(new Event(number, clean, null, "validated", durationMs, response.usage(), requestId));
                result.complete(parsed.proposal().orElseThrow());
            } else {
                // A malformed but repairable reply gets one bounded second chance with the exact validation error and
                // the failed answer as a corrective turn; a reply that is final or whose failure names a genuine
                // blocker is never resent.
                failure = new PlanFailure(
                        failure.code(), cap(redact.apply(failure.detail()), 2000), number, failure.facts());
                if (!repaired
                        && number < attempts
                        && repairable(failure)
                        && deadlineNanos - System.nanoTime() > TimeUnit.MILLISECONDS.toNanos(TRANSPORT_RETRY_MILLIS)) {
                    repaired = true;
                    repair(failure, response, clean, number);
                    return;
                }
                giveUp(failure, clean, durationMs, response.usage());
            }
        }

        /**
         * A second bounded send after one repairable rejection: the same system prompt, then the failed answer and the
         * exact validation error the validator produced. The corrected proposal still runs through the same parser and
         * the caller still applies the standard admission, so no unvalidated plan can act. Anything else — a genuine
         * blocker, a truncation, cancellation — is not a repair.
         */
        private void repair(PlanFailure failure, LlmResponse response, String clean, int number) {
            var corrective = new java.util.ArrayList<Message>(messages);
            if (failure.code() == PlanFailure.Code.TRUNCATED) {
                // A cut reply already spent the output room and its partial JSON can be huge, so the compact retry
                // does not send it back; it asks only for the smallest next stage in a fresh reply.
                corrective.add(
                        Message.assistant("(the previous reply was cut off at the output token limit)", List.of()));
                corrective.add(Message.user("That reply was cut at the output token limit. Answer with one smaller "
                        + "compact JSON object only: the smallest next stage, at most 4 actions, omit optional "
                        + "arguments and prose, in the same shape and with the same tools."));
            } else {
                // The corrective turn sends the already redacted, capped text, never the raw provider echo: a
                // configured secret the model repeated must not travel back to the provider a second time.
                corrective.add(Message.assistant(clean == null ? "" : clean, List.of()));
                corrective.add(Message.user("That plan could not be used: " + failure.detail()
                        + "\nAnswer with one corrected JSON object only, in the same shape and with the same tools."));
            }
            emit(new Event(number, "", failure, "repair", durationMs(), response.usage(), requestId));
            attemptCorrected(number + 1, corrective);
        }

        /**
         * True for the malformed shapes a model can reliably correct from the exact error: unreadable JSON, prose
         * instead of a plan, an empty answer, a valid envelope whose steps fail validation, or a plan over a limit. A
         * genuine blocker is the planner doing its job, and a cancellation is not the model's to fix. A truncation is
         * retried once as a compact-reply corrective send (without the cut text), inside the same consultation
         * deadline.
         */
        private static boolean repairable(PlanFailure failure) {
            if (failure == null) return false;
            return switch (failure.code()) {
                case BROKEN_JSON, NO_JSON, EMPTY_REPLY, STEPS_INVALID, LIMIT_EXCEEDED, TOO_LARGE, TRUNCATED -> true;
                case REQUEST_FAILED, TIMEOUT, CANCELLED, BLOCKED -> false;
            };
        }

        /** One corrected send, spending what remains of the consultation's single deadline. */
        private void attemptCorrected(int number, List<Message> corrective) {
            if (number > attempts) {
                // The corrected send is still one provider attempt: it cannot outlast the configured budget.
                giveUp(
                        new PlanFailure(PlanFailure.Code.REQUEST_FAILED, "planner attempts are exhausted", number),
                        "",
                        -1L,
                        null);
                return;
            }
            lastCorrective = List.copyOf(corrective);
            correctingSend = true;
            long remainingNanos = deadlineNanos - System.nanoTime();
            if (remainingNanos <= 0L) {
                failTimeout(number, "the planner deadline had already passed");
                return;
            }
            CompletableFuture<LlmResponse> request;
            try {
                synchronized (this) {
                    if (result.isDone() || closed || cancelledAt(number)) return;
                    attemptStartedNanos = System.nanoTime();
                    attemptNumber = number;
                    LlmGateway active = gateway.get();
                    RequestTelemetry telemetry = new RequestTelemetry(
                            requestId, 0L, number, attempt -> {}, "planner", active.providerName(), active.modelName());
                    signal(new Signal(
                            requestId, number, STAGE_START, promptChars, active.modelName(), deadlineEpochMs(), -1L));
                    request = Objects.requireNonNull(active.completeJson(
                            system,
                            List.copyOf(corrective),
                            OUTPUT_MULTIPLIER,
                            PlannerParser.MAX_REPLY_TOKENS,
                            telemetry));
                    pending = request;
                }
            } catch (RuntimeException error) {
                transportFailed(error, number);
                return;
            }
            // The corrected send is observable on a slow provider too; the one-per-consultation latch keeps it unique.
            scheduleWarning();
            request.copy().orTimeout(remainingNanos, TimeUnit.NANOSECONDS).whenComplete((response, error) -> {
                Throwable cause = PlanFailure.unwrap(error);
                if (cause instanceof TimeoutException) request.cancel(true);
                if (result.isDone() || closed) return;
                if (error != null || response == null) {
                    transportFailed(cause == null ? new IllegalStateException() : cause, number);
                    return;
                }
                try {
                    finish(response, number);
                } catch (RuntimeException failure) {
                    transportFailed(failure, number);
                }
            });
        }

        private void transportFailed(Throwable error, int number) {
            if (closed) return;
            Throwable cause = PlanFailure.unwrap(error);
            boolean timedOut = cause instanceof TimeoutException;
            var failure = new PlanFailure(
                    timedOut ? PlanFailure.Code.TIMEOUT : PlanFailure.Code.REQUEST_FAILED,
                    cause.getClass().getSimpleName(),
                    number);
            boolean transientFault =
                    timedOut || (cause instanceof LlmException llm && llm.kind().retryable());
            long pauseMillis = TRANSPORT_RETRY_MILLIS * number;
            // The deadline covers the whole consultation: a timeout spends it, so a re-send is scheduled only when the
            // pause and the next send still fit.
            boolean budgetLeft = deadlineNanos - System.nanoTime() > TimeUnit.MILLISECONDS.toNanos(pauseMillis);
            if (!transientFault || number >= attempts || !budgetLeft) {
                giveUp(failure, "", durationMs(), null);
                return;
            }
            CompletableFuture<Void> retry = new CompletableFuture<>();
            synchronized (this) {
                if (result.isDone() || cancelledAt(number)) return;
                pending = retry;
            }
            emit(new Event(number, "", failure, "transport-retry", durationMs(), null, requestId));
            if (correctingSend) {
                // A retried corrective send must keep its corrective messages, not fall back to the original prompt.
                List<Message> corrective = lastCorrective;
                retry.completeOnTimeout(null, pauseMillis, TimeUnit.MILLISECONDS)
                        .thenRunAsync(() -> attemptCorrected(number + 1, corrective));
            } else {
                retry.completeOnTimeout(null, pauseMillis, TimeUnit.MILLISECONDS)
                        .thenRunAsync(() -> attempt(number + 1));
            }
        }

        /** A deadline that ran out before or between sends; it is never given a fresh window. */
        private void failTimeout(int number, String detail) {
            if (closed || result.isDone()) return;
            giveUp(new PlanFailure(PlanFailure.Code.TIMEOUT, detail, number), "", -1L, null);
        }

        private boolean cancelledAt(int number) {
            if (!cancelled.getAsBoolean()) return false;
            cancel(number);
            return true;
        }

        /**
         * The turn that asked for this plan is gone. The consultation closes with its own terminal record so the
         * request never appears to be waiting forever; a late provider answer afterwards emits nothing because
         * {@link #closed} is already set.
         */
        private void cancel(int number) {
            if (closed) return;
            int attempt = Math.max(1, number);
            long durationMs = durationMs();
            closeQuietly();
            PlanFailure failure = new PlanFailure(PlanFailure.Code.CANCELLED, "cancelled", attempt);
            emit(new Event(attempt, "", failure, "given up", durationMs, null, requestId));
            // A future the caller already cancelled accepts no value; a cancellation raised by the turn's own flag
            // still has a caller waiting for the exception.
            result.completeExceptionally(new PlannerException(failure));
        }

        /** Marks the consultation terminal and stops any warning timer still running. */
        private void closeQuietly() {
            closed = true;
            CompletableFuture<?> timer;
            synchronized (this) {
                timer = warning;
                warning = null;
            }
            if (timer != null) timer.cancel(false);
        }

        private long durationMs() {
            return attemptStartedNanos <= 0L
                    ? -1L
                    : Math.max(0L, (System.nanoTime() - attemptStartedNanos) / 1_000_000L);
        }

        private long elapsedMs() {
            return Math.max(0L, (System.nanoTime() - attemptStartedNanos) / 1_000_000L);
        }

        private void giveUp(PlanFailure failure, String reply, long durationMs, Usage usage) {
            if (closed) return;
            closeQuietly();
            emit(new Event(failure.attempt(), reply, failure, "given up", durationMs, usage, requestId));
            result.completeExceptionally(new PlannerException(failure));
        }
    }

    private void emit(Event event) {
        // Diagnostics must never change whether a valid plan can be used.
        try {
            observer.accept(event);
        } catch (RuntimeException ignored) {
        }
    }

    private void signal(Signal signal) {
        try {
            signals.accept(signal);
        } catch (RuntimeException ignored) {
        }
    }

    private static String cap(String text, int limit) {
        return text.length() > limit ? text.substring(0, limit) + "…" : text;
    }
}
