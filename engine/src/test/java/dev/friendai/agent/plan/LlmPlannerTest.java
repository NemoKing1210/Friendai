package dev.friendai.agent.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.goal.Goal;
import dev.friendai.agent.goal.GoalStatus;
import dev.friendai.agent.llm.model.LlmErrorKind;
import dev.friendai.agent.llm.model.LlmException;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.turn.LlmGateway;
import dev.friendai.testutil.FakeGateway;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class LlmPlannerTest {
    private static final JsonObject SCHEMA =
            JsonParser.parseString("{\"type\":\"object\",\"properties\":{}}").getAsJsonObject();
    private static final String GOOD = "{\"rationale\":\"r\",\"steps\":[{\"tool\":\"jump\"}]}";

    /** A JSON-only gateway that can be scripted with failures before the replies, like a flaky provider. */
    private static final class ScriptedGateway implements LlmGateway {
        final Queue<CompletableFuture<LlmResponse>> queue = new ArrayDeque<>();
        final List<List<Message>> jsonRequests = new ArrayList<>();
        int maxOutputTokens = -1;

        void failNext(Throwable error) {
            queue.add(CompletableFuture.failedFuture(error));
        }

        void enqueue(String json) {
            queue.add(CompletableFuture.completedFuture(FakeGateway.text(json)));
        }

        void enqueue(LlmResponse response) {
            queue.add(CompletableFuture.completedFuture(response));
        }

        CompletableFuture<LlmResponse> pending() {
            CompletableFuture<LlmResponse> future = new CompletableFuture<>();
            queue.add(future);
            return future;
        }

        @Override
        public CompletableFuture<LlmResponse> complete(String system, List<Message> messages, List<ToolSpec> tools) {
            throw new UnsupportedOperationException("the planner only asks for JSON");
        }

        @Override
        public CompletableFuture<LlmResponse> completeJson(
                String system,
                List<Message> messages,
                int outputMultiplier,
                int maxOutputTokens,
                dev.friendai.agent.llm.RequestTelemetry telemetry) {
            this.maxOutputTokens = maxOutputTokens;
            return completeJson(system, messages, outputMultiplier);
        }

        @Override
        public CompletableFuture<LlmResponse> completeJson(
                String system, List<Message> messages, int outputMultiplier) {
            jsonRequests.add(new ArrayList<>(messages));
            CompletableFuture<LlmResponse> next = queue.poll();
            return next == null
                    ? CompletableFuture.failedFuture(new IllegalStateException("no response queued"))
                    : next;
        }
    }

    private final FakeGateway gateway = new FakeGateway();
    private final LlmPlanner planner = new LlmPlanner(() -> gateway, text -> text, 30, 12, 8192, 49152);

    private static PlannerInput input() {
        Goal goal = new Goal(1, "hop", List.of(), GoalStatus.ACTIVE, 0, 0, List.of(), 0, false);
        return new PlannerInput(
                goal, "w", "t", "", Optional.empty(), List.of(), "", Map.of("jump", SCHEMA), Set.of("jump"));
    }

    @Test
    void validReplyReturnsProposal() throws Exception {
        gateway.enqueue(FakeGateway.text(GOOD));
        PlanProposal proposal = planner.propose(input()).get();
        assertEquals("r", proposal.rationale());
        assertEquals(1, gateway.requests.size());
    }

    @Test
    void twoIndependentPlannersKeepDistinctConsultationIdsThroughRepairAndTerminalRecords() throws Exception {
        ScriptedGateway firstGateway = new ScriptedGateway();
        ScriptedGateway secondGateway = new ScriptedGateway();
        firstGateway.enqueue(FakeGateway.text("{\"steps\":[{\"tool\":\"missing\"}]}"));
        firstGateway.enqueue(FakeGateway.text(GOOD));
        secondGateway.enqueue(FakeGateway.text(GOOD));
        List<LlmPlanner.Event> firstEvents = java.util.Collections.synchronizedList(new ArrayList<>());
        List<LlmPlanner.Signal> firstSignals = java.util.Collections.synchronizedList(new ArrayList<>());
        List<LlmPlanner.Event> secondEvents = java.util.Collections.synchronizedList(new ArrayList<>());
        List<LlmPlanner.Signal> secondSignals = java.util.Collections.synchronizedList(new ArrayList<>());
        LlmPlanner first = new LlmPlanner(
                () -> firstGateway, text -> text, 30, 12, 8192, 49152, 2, firstEvents::add, firstSignals::add);
        LlmPlanner second = new LlmPlanner(
                () -> secondGateway, text -> text, 30, 12, 8192, 49152, 2, secondEvents::add, secondSignals::add);

        var firstResult = first.propose(input());
        var secondResult = second.propose(input());
        firstResult.get(5, TimeUnit.SECONDS);
        secondResult.get(5, TimeUnit.SECONDS);

        assertTrue(firstEvents.size() >= 2, "the first consultation records its repair and terminal: " + firstEvents);
        long firstId = firstEvents.getFirst().requestId();
        assertTrue(firstId > 0L);
        assertTrue(firstEvents.stream().allMatch(event -> event.requestId() == firstId), firstEvents.toString());
        assertTrue(
                firstSignals.stream().allMatch(signal -> signal.requestId() == firstId),
                "every start and warning carries the consultation id: " + firstSignals);
        long secondId = secondEvents.getFirst().requestId();
        assertTrue(secondId > 0L);
        assertTrue(secondEvents.stream().allMatch(event -> event.requestId() == secondId), secondEvents.toString());
        assertTrue(secondSignals.stream().allMatch(signal -> signal.requestId() == secondId), secondSignals.toString());
        assertTrue(firstId != secondId, "two independently built planners must not reuse one request id: " + firstId);
    }

    @Test
    void requestHasNoToolsAttached() throws Exception {
        gateway.enqueue(FakeGateway.text(GOOD));
        planner.propose(input()).get();
        assertTrue(gateway.requests.get(0).tools().isEmpty());
        assertTrue(gateway.requests.get(0).system().contains("one JSON object"));
    }

    @Test
    void aMalformedReplyGetsOneCorrectedSendWithTheExactError() throws Exception {
        // The first reply fails step validation, the corrected one is valid. Only the first is a planning problem a
        // model can fix from the exact error, so one corrective send is spent and the proposal is then accepted.
        gateway.enqueue(FakeGateway.text("{\"steps\":[{\"tool\":\"missing\"}]}"));
        gateway.enqueue(FakeGateway.text(GOOD));

        PlanProposal proposal = planner.propose(input()).get(5, TimeUnit.SECONDS);

        assertEquals("r", proposal.rationale());
        assertEquals(2, gateway.requests.size(), "one corrective send follows the malformed reply");
        var corrective = gateway.requests.get(1).messages();
        String last = corrective.getLast().text();
        assertTrue(last.contains("could not be used"), last);
        assertTrue(last.contains("unknown tool"), "the exact validation error is sent: " + last);
    }

    @Test
    void aSecondInvalidReplyIsFinalAndIsNotRequestedAGain() {
        gateway.enqueue(FakeGateway.text("prose instead of json"));
        gateway.enqueue(FakeGateway.text("still prose"));
        ExecutionException e = assertThrows(
                ExecutionException.class, () -> planner.propose(input()).get(5, TimeUnit.SECONDS));

        assertTrue(e.getCause() instanceof PlannerException, String.valueOf(e.getCause()));
        assertEquals(2, gateway.requests.size(), "exactly one repair, then the failure is final");
    }

    @Test
    void anOversizedReplyIsRejectedAndRepairedOnceWithinTheTightBound() throws Exception {
        ScriptedGateway strictGateway = new ScriptedGateway();
        List<LlmPlanner.Event> events = new ArrayList<>();
        LlmPlanner strict = new LlmPlanner(() -> strictGateway, text -> text, 30, 12, 8192, 49152, 2, events::add);
        strictGateway.enqueue("{\"rationale\":\"" + "x".repeat(PlannerParser.MAX_REPLY_CHARS + 1)
                + "\",\"steps\":[{\"tool\":\"jump\"}]}");
        strictGateway.enqueue(GOOD);

        PlanProposal proposal = strict.propose(input()).get(5, TimeUnit.SECONDS);

        assertEquals("r", proposal.rationale());
        assertEquals(2, strictGateway.jsonRequests.size(), "one bounded repair follows the oversized reply");
        assertEquals(
                PlannerParser.MAX_REPLY_TOKENS,
                strictGateway.maxOutputTokens,
                "the planner asks the provider for the compact reply room");
        assertEquals(PlanFailure.Code.TOO_LARGE, events.getFirst().failure().code());
        assertTrue(
                events.getFirst().failure().detail().contains("smallest next stage"),
                events.getFirst().failure().detail());
    }

    @Test
    void aReplyOverTheTokenBudgetIsRejectedAndRepaired() throws Exception {
        ScriptedGateway strictGateway = new ScriptedGateway();
        List<LlmPlanner.Event> events = new ArrayList<>();
        LlmPlanner strict = new LlmPlanner(() -> strictGateway, text -> text, 30, 12, 8192, 49152, 2, events::add);
        strictGateway.enqueue(new LlmResponse(
                GOOD,
                List.of(),
                StopReason.END,
                new dev.friendai.agent.llm.model.Usage(10, PlannerParser.MAX_REPLY_TOKENS + 1)));
        strictGateway.enqueue(
                new LlmResponse(GOOD, List.of(), StopReason.END, new dev.friendai.agent.llm.model.Usage(10, 100)));

        PlanProposal proposal = strict.propose(input()).get(5, TimeUnit.SECONDS);

        assertEquals("r", proposal.rationale());
        assertEquals(PlanFailure.Code.TOO_LARGE, events.getFirst().failure().code());
        assertTrue(
                events.getFirst().failure().detail().contains("output tokens"),
                events.getFirst().failure().detail());
        assertEquals(2, strictGateway.jsonRequests.size());
    }

    @Test
    void aGenuineBlockerIsNotRepaired() {
        gateway.enqueue(FakeGateway.text("{\"blocker\":\"no coal ore is known\"}"));
        ExecutionException e = assertThrows(
                ExecutionException.class, () -> planner.propose(input()).get(5, TimeUnit.SECONDS));
        assertTrue(e.getCause() instanceof PlannerException, String.valueOf(e.getCause()));
        assertEquals(1, gateway.requests.size(), "a named blocker is the planner's answer, not a mistake to repair");
    }

    @Test
    void gatewayFailurePropagatesWithoutDetails() {
        gateway.enqueueFailure(new IllegalStateException("401 key sk-secret-1"));
        ExecutionException e = assertThrows(
                ExecutionException.class, () -> planner.propose(input()).get());
        assertTrue(e.getCause() instanceof PlannerException);
        assertTrue(!e.getCause().getMessage().contains("sk-secret-1"), "the message must not echo gateway details");
    }

    @Test
    void aThrowingGatewayIsAFailureNotACrash() {
        LlmPlanner broken = new LlmPlanner(
                () -> {
                    throw new IllegalStateException("no gateway");
                },
                text -> text,
                30,
                12,
                8192,
                49152);
        ExecutionException e = assertThrows(
                ExecutionException.class, () -> broken.propose(input()).get());
        assertTrue(e.getCause() instanceof PlannerException);
    }

    @Test
    void aReplyThatNeverArrivesTimesOut() {
        CompletableFuture<?> pending = gateway.enqueuePending();
        LlmPlanner quick = new LlmPlanner(() -> gateway, text -> text, 1, 12, 8192, 49152, 1, event -> {});
        ExecutionException e = assertThrows(
                ExecutionException.class, () -> quick.propose(input()).get());
        assertTrue(e.getCause() instanceof PlannerException, String.valueOf(e.getCause()));
        assertEquals(
                PlanFailure.Code.TIMEOUT,
                ((PlannerException) e.getCause()).failure().code(),
                "a passed deadline is its own failure, not an unreachable provider");
        assertTrue(pending.isDone(), "the deadline settles the abandoned call");
    }

    @Test
    void aCallThatOutlivesTheWholeDeadlineIsNotSentAgain() {
        ScriptedGateway slow = new ScriptedGateway();
        CompletableFuture<LlmResponse> abandoned = slow.pending();
        slow.enqueue(GOOD);
        List<LlmPlanner.Event> events = new ArrayList<>();
        LlmPlanner once = new LlmPlanner(() -> slow, text -> text, 1, 12, 8192, 49152, 2, events::add);

        ExecutionException error = assertThrows(
                ExecutionException.class, () -> once.propose(input()).get(5, TimeUnit.SECONDS));

        PlanFailure failure = ((PlannerException) error.getCause()).failure();
        assertEquals(PlanFailure.Code.TIMEOUT, failure.code());
        assertEquals(1, slow.jsonRequests.size(), "the deadline covers the whole consultation, so it is not re-sent");
        assertTrue(abandoned.isDone(), "the deadline settles the abandoned request");
        assertEquals(PlanFailure.Code.TIMEOUT, events.getFirst().failure().code());
        assertEquals("given up", events.getFirst().disposition());
    }

    @Test
    void aRetryableTransportFailureRetriesTheSameRequest() throws Exception {
        ScriptedGateway flaky = new ScriptedGateway();
        flaky.failNext(new LlmException(LlmErrorKind.TIMEOUT, "timed out"));
        flaky.enqueue(GOOD);
        List<LlmPlanner.Event> events = new ArrayList<>();
        LlmPlanner retrying = new LlmPlanner(() -> flaky, text -> text, 30, 12, 8192, 49152, 2, events::add);

        PlanProposal proposal = retrying.propose(input()).get(5, TimeUnit.SECONDS);

        assertEquals("r", proposal.rationale());
        assertEquals(2, flaky.jsonRequests.size(), "the failed request is sent once more");
        assertEquals(
                flaky.jsonRequests.get(0).size(),
                flaky.jsonRequests.get(1).size(),
                "a transport retry repeats the request instead of adding a repair turn");
        assertEquals(
                1,
                events.stream()
                        .filter(event -> "transport-retry".equals(event.disposition()))
                        .count());
    }

    @Test
    void theConfiguredAttemptsBoundEveryRetryableTransportFault() throws Exception {
        ScriptedGateway flaky = new ScriptedGateway();
        flaky.failNext(new LlmException(LlmErrorKind.TIMEOUT, "timed out"));
        flaky.failNext(new LlmException(LlmErrorKind.TIMEOUT, "timed out"));
        flaky.enqueue(GOOD);
        LlmPlanner retrying = new LlmPlanner(() -> flaky, text -> text, 30, 12, 8192, 49152, 3, event -> {});

        PlanProposal proposal = retrying.propose(input()).get(5, TimeUnit.SECONDS);

        assertEquals("r", proposal.rationale());
        assertEquals(3, flaky.jsonRequests.size(), "two re-sends fit the three configured attempts");
    }

    @Test
    void anAuthFailureIsNotRetried() {
        ScriptedGateway flaky = new ScriptedGateway();
        flaky.failNext(new LlmException(LlmErrorKind.AUTH, "bad key"));
        LlmPlanner retrying = new LlmPlanner(() -> flaky, text -> text, 30, 12, 8192, 49152);

        ExecutionException error = assertThrows(
                ExecutionException.class, () -> retrying.propose(input()).get(5, TimeUnit.SECONDS));

        assertTrue(error.getCause() instanceof PlannerException, String.valueOf(error.getCause()));
        assertEquals(1, flaky.jsonRequests.size(), "an auth failure is the answer, not a transient fault");
    }

    @Test
    void aCancelledTurnSchedulesNoFurtherAttempt() {
        ScriptedGateway flaky = new ScriptedGateway();
        flaky.failNext(new LlmException(LlmErrorKind.TIMEOUT, "timed out"));
        flaky.enqueue(GOOD);
        AtomicBoolean cancelled = new AtomicBoolean(false);
        LlmPlanner retrying = new LlmPlanner(() -> flaky, text -> text, 30, 12, 8192, 49152);

        CompletableFuture<PlanProposal> future = retrying.propose(input(), cancelled::get);
        cancelled.set(true);

        ExecutionException error = assertThrows(ExecutionException.class, () -> future.get(5, TimeUnit.SECONDS));
        assertTrue(error.getCause() instanceof PlannerException, String.valueOf(error.getCause()));
        assertEquals(1, flaky.jsonRequests.size(), "a stopped turn sends nothing more");
    }

    @Test
    void cancellingAProposalWhileAPlannerRetryIsWaitingSendsNothingMore() {
        ScriptedGateway flaky = new ScriptedGateway();
        flaky.failNext(new LlmException(LlmErrorKind.TIMEOUT, "timed out"));
        CompletableFuture<Void> retried = new CompletableFuture<>();
        AtomicInteger sends = new AtomicInteger();
        LlmPlanner retrying = new LlmPlanner(
                () -> {
                    if (sends.getAndIncrement() != 0) retried.complete(null);
                    return flaky;
                },
                text -> text,
                30,
                12,
                8192,
                49152);

        var proposal = retrying.propose(input());
        proposal.cancel(true);

        assertThrows(java.util.concurrent.TimeoutException.class, () -> retried.get(1, TimeUnit.SECONDS));
    }

    @Test
    void cancellingAConsultationWithAnAnswerInFlightClosesItOnce() {
        ScriptedGateway gateway = new ScriptedGateway();
        gateway.pending();
        List<LlmPlanner.Event> events = new ArrayList<>();
        List<LlmPlanner.Signal> signals = new ArrayList<>();
        LlmPlanner planner =
                new LlmPlanner(() -> gateway, text -> text, 30, 12, 8192, 49152, 2, events::add, signals::add);

        long beforeStart = System.currentTimeMillis();
        CompletableFuture<PlanProposal> future = planner.propose(input());
        long afterStart = System.currentTimeMillis();
        future.cancel(true);

        assertEquals(1, signals.size(), "the send is visible before it finishes: " + signals);
        assertEquals(LlmPlanner.STAGE_START, signals.getFirst().stage());
        long deadlineMs = signals.getFirst().deadlineMs();
        assertTrue(
                deadlineMs >= beforeStart && deadlineMs <= afterStart + 31_000L,
                "the signal carries the deadline as a millisecond epoch timestamp: " + deadlineMs);
        assertEquals(1, events.size(), "a cancelled consultation closes exactly once: " + events);
        assertEquals("given up", events.getFirst().disposition());
        assertEquals(PlanFailure.Code.CANCELLED, events.getFirst().failure().code());
        assertEquals(1, events.getFirst().attempt());
        assertTrue(events.getFirst().requestId() > 0L, "the terminal record carries its consultation id");
        assertEquals(signals.getFirst().requestId(), events.getFirst().requestId());
    }

    @Test
    void aStoppedTurnThatNeverSentClosesTheConsultationToo() {
        ScriptedGateway idle = new ScriptedGateway();
        List<LlmPlanner.Event> events = new ArrayList<>();
        LlmPlanner planner =
                new LlmPlanner(() -> idle, text -> text, 30, 12, 8192, 49152, 2, events::add, signal -> {});

        ExecutionException error = assertThrows(
                ExecutionException.class,
                () -> planner.propose(input(), () -> true).get(5, TimeUnit.SECONDS));

        assertEquals(
                PlanFailure.Code.CANCELLED,
                ((PlannerException) error.getCause()).failure().code());
        assertEquals(1, events.size(), "the cancellation still closes the request: " + events);
        assertEquals(PlanFailure.Code.CANCELLED, events.getFirst().failure().code());
        assertEquals(0, idle.jsonRequests.size(), "a stopped turn sends nothing");
    }

    @Test
    void aLateAnswerAfterCancellationEmitsNothingExtra() throws Exception {
        ScriptedGateway gateway = new ScriptedGateway();
        CompletableFuture<LlmResponse> pending = gateway.pending();
        List<LlmPlanner.Event> events = new ArrayList<>();
        LlmPlanner planner =
                new LlmPlanner(() -> gateway, text -> text, 30, 12, 8192, 49152, 2, events::add, signal -> {});

        planner.propose(input()).cancel(true);
        pending.complete(FakeGateway.text(GOOD));
        Thread.sleep(50L);

        assertEquals(1, events.size(), "the cancelled request is not closed a second time: " + events);
        assertEquals(PlanFailure.Code.CANCELLED, events.getFirst().failure().code());
    }

    @Test
    void aLongWaitWarnsOnceBeforeTheDeadline() throws Exception {
        ScriptedGateway gateway = new ScriptedGateway();
        CompletableFuture<LlmResponse> pending = gateway.pending();
        List<LlmPlanner.Signal> signals = new ArrayList<>();
        LlmPlanner planner =
                new LlmPlanner(() -> gateway, text -> text, 2, 12, 8192, 49152, 1, event -> {}, signals::add);

        CompletableFuture<PlanProposal> future = planner.propose(input());
        Thread.sleep(1_500L);
        pending.complete(FakeGateway.text(GOOD));
        future.get(5, TimeUnit.SECONDS);

        List<LlmPlanner.Signal> warnings = signals.stream()
                .filter(signal -> LlmPlanner.STAGE_TIMEOUT_WARNING.equals(signal.stage()))
                .toList();
        assertEquals(1, warnings.size(), "one long wait warns exactly once: " + signals);
        assertEquals(signals.getFirst().requestId(), warnings.getFirst().requestId());
        assertTrue(warnings.getFirst().elapsedMs() > 0L, "the warning reports how long the wait already lasted");
    }

    @Test
    void aFastAnswerNeverWarns() throws Exception {
        ScriptedGateway gateway = new ScriptedGateway();
        gateway.enqueue(GOOD);
        List<LlmPlanner.Signal> signals = new ArrayList<>();
        LlmPlanner planner =
                new LlmPlanner(() -> gateway, text -> text, 30, 12, 8192, 49152, 2, event -> {}, signals::add);

        planner.propose(input()).get(5, TimeUnit.SECONDS);
        Thread.sleep(100L);

        assertTrue(
                signals.stream().noneMatch(signal -> LlmPlanner.STAGE_TIMEOUT_WARNING.equals(signal.stage())),
                "a normal answer carries no warning: " + signals);
    }

    @Test
    void aTurnCancelledBeforeTheFirstSendAsksForNothing() {
        ScriptedGateway idle = new ScriptedGateway();
        LlmPlanner repairing = new LlmPlanner(() -> idle, text -> text, 30, 12, 8192, 49152);

        ExecutionException error = assertThrows(
                ExecutionException.class,
                () -> repairing.propose(input(), () -> true).get(5, TimeUnit.SECONDS));

        assertTrue(error.getCause() instanceof PlannerException, String.valueOf(error.getCause()));
        assertEquals(0, idle.jsonRequests.size(), "a stopped turn sends nothing");
    }

    @Test
    void aCorrectiveSendCarriesTheRedactedTextNotTheRawEcho() throws Exception {
        // A configured secret pattern is redacted before it leaves; the corrective assistant turn must resend the
        // redacted text, never a second copy of the provider's raw echo.
        var scripted = new ScriptedGateway();
        scripted.enqueue("{\"steps\":[{\"tool\":\"missing\",\"secret\":\"sk-leak-1\"}]}");
        scripted.enqueue(GOOD);
        LlmPlanner redacting =
                new LlmPlanner(() -> scripted, text -> text.replace("sk-leak-1", "***"), 30, 12, 8192, 49152);

        redacting.propose(input()).get(5, TimeUnit.SECONDS);

        assertEquals(2, scripted.jsonRequests.size());
        String correctiveText = scripted.jsonRequests.get(1).get(1).text();
        assertTrue(correctiveText.contains("***"), "the corrective turn is redacted: " + correctiveText);
        assertTrue(!correctiveText.contains("sk-leak-1"), "the secret is not sent back: " + correctiveText);
    }

    @Test
    void aTruncatedReplyGetsOneCompactCorrectiveSendWithoutTheCutText() throws Exception {
        ScriptedGateway scripted = new ScriptedGateway();
        List<LlmPlanner.Event> events = new ArrayList<>();
        LlmPlanner truncating = new LlmPlanner(() -> scripted, text -> text, 30, 12, 8192, 49152, 2, events::add);
        String cut = "{\"rationale\":\"cut\",\"steps\":[{\"tool\":\"jump\"}";
        scripted.enqueue(new LlmResponse(
                cut, List.of(), StopReason.MAX_TOKENS, new dev.friendai.agent.llm.model.Usage(100, 3200)));
        scripted.enqueue(FakeGateway.text(GOOD));

        PlanProposal proposal = truncating.propose(input()).get(5, TimeUnit.SECONDS);

        assertEquals("r", proposal.rationale());
        assertEquals(2, scripted.jsonRequests.size(), "one compact corrective send follows the cut reply");
        String corrective = scripted.jsonRequests.get(1).getLast().text();
        assertTrue(corrective.contains("cut at the output token limit"), corrective);
        assertTrue(corrective.contains("smaller compact JSON object"), corrective);
        assertTrue(
                scripted.jsonRequests.get(1).stream()
                        .noneMatch(message -> message.text().contains("\"cut\"")),
                "the partial cut text is not sent back");
        assertEquals("repair", events.getFirst().disposition());
        assertEquals(PlanFailure.Code.TRUNCATED, events.getFirst().failure().code());
        assertEquals("validated", events.getLast().disposition());
    }

    @Test
    void aSecondTruncatedReplyIsFinal() {
        ScriptedGateway scripted = new ScriptedGateway();
        List<LlmPlanner.Event> events = new ArrayList<>();
        LlmPlanner truncating = new LlmPlanner(() -> scripted, text -> text, 30, 12, 8192, 49152, 2, events::add);
        String cut = "{\"rationale\":\"cut\",\"steps\":[{\"tool\":\"jump\"}";
        for (int i = 0; i < 2; i++) {
            scripted.enqueue(new LlmResponse(
                    cut, List.of(), StopReason.MAX_TOKENS, new dev.friendai.agent.llm.model.Usage(100, 3200)));
        }

        ExecutionException error = assertThrows(
                ExecutionException.class, () -> truncating.propose(input()).get(5, TimeUnit.SECONDS));

        PlanFailure failure = ((PlannerException) error.getCause()).failure();
        assertEquals(PlanFailure.Code.TRUNCATED, failure.code());
        assertEquals(2, scripted.jsonRequests.size(), "at most one compact retry, then final");
        LlmPlanner.Event terminal = events.stream()
                .filter(event -> "given up".equals(event.disposition()))
                .findFirst()
                .orElseThrow();
        assertEquals(PlanFailure.Code.TRUNCATED, terminal.failure().code());
        assertEquals(cut, terminal.reply().substring(0, cut.length()));
    }

    @Test
    void aSlowCorrectiveSendWarnsOnce() throws Exception {
        var scripted = new ScriptedGateway();
        scripted.enqueue("prose instead of json");
        CompletableFuture<LlmResponse> slow = scripted.pending();
        List<LlmPlanner.Signal> signals = new ArrayList<>();
        LlmPlanner planner =
                new LlmPlanner(() -> scripted, text -> text, 2, 12, 8192, 49152, 2, event -> {}, signals::add);

        CompletableFuture<PlanProposal> future = planner.propose(input());
        Thread.sleep(1_500L);
        slow.complete(FakeGateway.text(GOOD));
        future.get(5, TimeUnit.SECONDS);

        long warnings = signals.stream()
                .filter(signal -> LlmPlanner.STAGE_TIMEOUT_WARNING.equals(signal.stage()))
                .count();
        assertEquals(1, warnings, "a slow corrective send warns exactly once: " + signals);
    }
}
