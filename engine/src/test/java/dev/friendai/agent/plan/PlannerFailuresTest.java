package dev.friendai.agent.plan;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonParser;
import dev.friendai.agent.goal.Goal;
import dev.friendai.agent.goal.GoalStatus;
import dev.friendai.agent.llm.model.*;
import dev.friendai.foundation.diagnostics.SecretRedactor;
import dev.friendai.testutil.FakeGateway;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;

class PlannerFailuresTest {
    private static final String GOOD = "{\"steps\":[{\"tool\":\"jump\"}]}";

    private static PlannerInput input() {
        return new PlannerInput(
                new Goal(1, "hop", List.of(), GoalStatus.ACTIVE, 0, 0, List.of(), 0, false),
                "world",
                "jump",
                "",
                Optional.empty(),
                List.of(),
                "",
                Map.of(
                        "jump",
                        JsonParser.parseString("{\"type\":\"object\",\"properties\":{}}")
                                .getAsJsonObject()),
                Set.of("jump"));
    }

    private static PlannerParser.Parsed parse(String text) {
        return PlannerParser.parse(text, input().schemas(), input().allTools(), 12, 8192, 49152);
    }

    @Test
    void replyShapesHaveDistinctFailuresAndFencesStillWork() {
        assertTrue(parse("```json\n" + GOOD + "\n```").ok());
        assertEquals(PlanFailure.Code.EMPTY_REPLY, parse("").failure().code());
        assertEquals(PlanFailure.Code.NO_JSON, parse("Please jump").failure().code());
        var broken = parse("{\"steps\": [}").failure();
        assertEquals(PlanFailure.Code.BROKEN_JSON, broken.code());
        assertTrue(broken.detail().contains("line") && broken.detail().contains("column"), broken.detail());
        assertEquals(
                PlanFailure.Code.STEPS_INVALID,
                parse("{\"steps\":[{\"tool\":\"missing\"}]}").failure().code());
        assertTrue(
                parse("{\"steps\":[{\"tool\":\"missing\"}]}").failure().detail().contains("step 1"));
        assertEquals(
                PlanFailure.Code.TOO_LARGE,
                parse(" ".repeat(PlannerParser.MAX_REPLY_CHARS + 1)).failure().code());
    }

    @Test
    void malformedOuterPlanCannotBeSalvagedAsInnerAction() {
        assertEquals(
                PlanFailure.Code.BROKEN_JSON,
                parse("{\"steps\":[{\"tool\":\"jump\"}]").failure().code());
    }

    @Test
    void strictJsonRejectsUnquotedNamesAndTrailingComma() {
        assertEquals(
                PlanFailure.Code.BROKEN_JSON,
                parse("{steps:[{tool:'jump'}]}").failure().code());
        assertEquals(
                PlanFailure.Code.BROKEN_JSON,
                parse("{\"steps\":[{\"tool\":\"jump\"}],}").failure().code());
    }

    @Test
    void aRejectionCarriesRedactedEvidenceAndSpecificFailure() {
        FakeGateway gateway = new FakeGateway();
        gateway.enqueue(FakeGateway.text("secret-key prose"));
        gateway.enqueue(FakeGateway.text("secret-key prose again"));
        List<LlmPlanner.Event> events = new ArrayList<>();
        var planner = new LlmPlanner(
                () -> gateway, SecretRedactor.of(() -> List.of("secret-key")), 30, 12, 8192, 49152, 2, events::add);
        var error = assertThrows(
                ExecutionException.class, () -> planner.propose(input()).get());
        assertTrue(error.getCause() instanceof PlannerException, String.valueOf(error.getCause()));
        assertEquals(2, gateway.requests.size(), "one repair, then the second rejection is final");
        assertTrue(events.stream().noneMatch(e -> e.toString().contains("secret-key")));
        assertEquals(
                PlanFailure.Code.NO_JSON,
                events.stream()
                        .filter(e -> "given up".equals(e.disposition()))
                        .findFirst()
                        .orElseThrow()
                        .failure()
                        .code());
        assertEquals("repair", events.getFirst().disposition());
        assertTrue(
                events.stream().anyMatch(e -> "given up".equals(e.disposition())),
                "the failure is reported once the repair is also rejected");
    }

    @Test
    void truncationWinsOverEvenAValidObject() {
        FakeGateway gateway = new FakeGateway();
        gateway.enqueue(new LlmResponse(GOOD, List.of(), StopReason.MAX_TOKENS, new Usage(1, 1)));
        gateway.enqueue(new LlmResponse(GOOD, List.of(), StopReason.MAX_TOKENS, new Usage(1, 1)));
        List<LlmPlanner.Event> events = new ArrayList<>();
        var error = assertThrows(
                ExecutionException.class,
                () -> new LlmPlanner(() -> gateway, s -> s, 30, 12, 8192, 49152, 2, events::add)
                        .propose(input())
                        .get());
        assertTrue(error.getCause() instanceof PlannerException, String.valueOf(error.getCause()));
        assertEquals(PlanFailure.Code.TRUNCATED, events.getFirst().failure().code());
        assertEquals(2, gateway.jsonRequests.size(), "one compact retry, then the truncation is final");
        assertTrue(events.stream().anyMatch(e -> "repair".equals(e.disposition())));
    }

    @Test
    void transportFailureDoesNotRetryOrLeakCauseMessages() {
        FakeGateway gateway = new FakeGateway();
        gateway.enqueueFailure(new CompletionException(new IllegalStateException("secret")));
        var e = assertThrows(
                ExecutionException.class,
                () -> new LlmPlanner(() -> gateway, s -> s, 30, 12, 8192, 49152, 4, x -> {})
                        .propose(input())
                        .get());
        var failure = ((PlannerException) e.getCause()).failure();
        assertEquals(PlanFailure.Code.REQUEST_FAILED, failure.code());
        assertEquals("IllegalStateException", failure.detail());
        assertEquals(1, gateway.requests.size());
        assertFalse(e.getCause().getMessage().contains("secret"));
    }

    @Test
    void configuredAttemptCountBoundsOnlyTheTransportRetry() {
        FakeGateway gateway = new FakeGateway();
        gateway.enqueueFailure(new LlmException(LlmErrorKind.TIMEOUT, "timed out"));
        gateway.enqueue(FakeGateway.text(GOOD));
        var e = assertThrows(
                ExecutionException.class,
                () -> new LlmPlanner(() -> gateway, s -> s, 30, 12, 8192, 49152, 1, x -> {})
                        .propose(input())
                        .get());
        assertEquals(
                PlanFailure.Code.REQUEST_FAILED,
                ((PlannerException) e.getCause()).failure().code());
        assertEquals(1, gateway.requests.size(), "one attempt means no second send");
    }

    @Test
    void ownerMessagesAreLocalizedAndNeverIncludeInternalDetails() {
        for (var code : PlanFailure.Code.values()) {
            var message = PlanFailure.ownerMessage(new CompletionException(new ExecutionException(
                    new PlannerException(new PlanFailure(code, "dev.secret.Exception secret", 2)))));
            assertTrue(message.key().startsWith("friendai.freetime.no_plan."));
            assertTrue(message.args().stream()
                    .noneMatch(a ->
                            a.toString().contains("Exception") || a.toString().contains("dev.secret")));
        }
    }

    @Test
    void ownerFactsAreSafeEnglishForModelPrompts() {
        for (var code : PlanFailure.Code.values()) {
            String fact = PlanFailure.ownerFact(new CompletionException(new ExecutionException(
                    new PlannerException(new PlanFailure(code, "dev.secret.Exception secret", 2)))));
            assertFalse(fact.isBlank(), code.name());
            assertFalse(fact.contains("Exception"), fact);
            assertFalse(fact.contains("dev.secret"), fact);
            assertFalse(fact.contains("secret"), fact);
        }
        assertEquals(
                "the plan was rejected at step 3",
                PlanFailure.ownerFact(new PlannerException(
                        new PlanFailure(PlanFailure.Code.STEPS_INVALID, "step 3: unknown tool 'x'", 1))));
    }

    @Test
    void everyRejectedShapeCarriesItsCodeAndIsNotResent() {
        String[] replies = {"prose", "", "{\"steps\":", "{\"steps\":[}"};
        PlanFailure.Code[] codes = {
            PlanFailure.Code.NO_JSON,
            PlanFailure.Code.EMPTY_REPLY,
            PlanFailure.Code.TRUNCATED,
            PlanFailure.Code.BROKEN_JSON
        };
        for (int i = 0; i < replies.length; i++) {
            FakeGateway gateway = new FakeGateway();
            gateway.enqueue(new LlmResponse(
                    replies[i], List.of(), i == 2 ? StopReason.MAX_TOKENS : StopReason.END, new Usage(0, 0)));
            // A second, equally malformed answer, so the single allowed repair is also rejected.
            gateway.enqueue(new LlmResponse(
                    replies[i], List.of(), i == 2 ? StopReason.MAX_TOKENS : StopReason.END, new Usage(0, 0)));
            List<LlmPlanner.Event> events = new ArrayList<>();
            var error = assertThrows(
                    ExecutionException.class,
                    () -> new LlmPlanner(() -> gateway, s -> s, 30, 12, 8192, 49152, 2, events::add)
                            .propose(input())
                            .get());
            assertTrue(error.getCause() instanceof PlannerException, String.valueOf(error.getCause()));
            LlmPlanner.Event terminal = events.stream()
                    .filter(e -> "given up".equals(e.disposition()))
                    .findFirst()
                    .orElseThrow();
            assertEquals(codes[i], terminal.failure().code());
            assertEquals(replies[i], terminal.reply());
            assertEquals(2, gateway.jsonRequests.size(), "at most one repair, then final");
        }
    }

    @Test
    void secretInARejectedReplyIsRedactedBeforeTruncation() {
        String secret = "s".repeat(2200);
        FakeGateway gateway = new FakeGateway();
        gateway.enqueue(FakeGateway.text("{\"steps\":[{\"tool\":\"" + secret + "\"}]}"));
        gateway.enqueue(FakeGateway.text("{\"steps\":[{\"tool\":\"" + secret + "\"}]}"));
        List<LlmPlanner.Event> events = new ArrayList<>();
        var error = assertThrows(
                ExecutionException.class,
                () -> new LlmPlanner(
                                () -> gateway,
                                SecretRedactor.of(() -> List.of(secret)),
                                30,
                                12,
                                8192,
                                49152,
                                2,
                                events::add)
                        .propose(input())
                        .get());
        assertTrue(error.getCause() instanceof PlannerException, String.valueOf(error.getCause()));
        LlmPlanner.Event terminal = events.stream()
                .filter(e -> "given up".equals(e.disposition()))
                .findFirst()
                .orElseThrow();
        assertFalse(terminal.failure().detail().contains("s".repeat(20)));
        assertTrue(terminal.failure().detail().contains("***"));
        assertEquals(2, gateway.requests.size(), "one repair, then the second rejection is final");
    }

    @Test
    void aPassedDeadlineIsExplainedAsATimeout() {
        var message = PlanFailure.ownerMessage(
                new PlannerException(new PlanFailure(PlanFailure.Code.TIMEOUT, "TimeoutException", 2)));
        assertEquals("friendai.freetime.no_plan.timeout", message.key());
    }

    @Test
    void aLimitOverrunIsLocalizedWithoutItsInternalValues() {
        var message = PlanFailure.ownerMessage(new PlannerException(new PlanFailure(
                PlanFailure.Code.LIMIT_EXCEEDED,
                "plan: worst-case action count exceeds 12 (the plan needs 13)",
                1,
                Map.of("limitKind", "steps", "observed", "13", "limit", "12"))));
        assertEquals("friendai.freetime.no_plan.too_large", message.key());
        assertTrue(message.args().isEmpty(), "measured values stay in the record, not in the owner's sentence");
    }

    @Test
    void rejectedStepIsTranslatedInsteadOfEchoingQueueDiagnostic() {
        var message = PlanFailure.ownerMessage(new PlannerException(
                new PlanFailure(PlanFailure.Code.STEPS_INVALID, "step 3: unknown tool 'private_tool'", 1)));
        assertEquals(
                dev.friendai.foundation.text.UserMessage.of("friendai.freetime.no_plan.step", 3),
                message.args().getFirst());
    }
}
