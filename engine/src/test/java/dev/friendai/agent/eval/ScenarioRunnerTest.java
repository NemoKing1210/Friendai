package dev.friendai.agent.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.Gson;
import dev.friendai.testutil.FakeGateway;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** The false-confirmation counter and the expectation that reads it. */
class ScenarioRunnerTest {

    @Test
    void wrongQuantityAndForbiddenActionFailEvenWhenTheFakeToolSucceeds() {
        Scenario scenario = new Gson().fromJson("""
                {"name":"wrong_count","playerSays":"Move to the second point.",
                 "replies":[{"calls":[{"tool":"go_to","args":{"x":1}}]}, {"text":"On my way."}],
                 "expect":{"requiredCalls":[{"tool":"go_to","args":{"x":2}}],
                   "forbiddenCalls":[{"tool":"go_to","args":{"x":1}}],"settled":true}}
                """, Scenario.class);
        ScenarioRunner.Result result = ScenarioRunner.run(scenario);
        assertFalse(result.passed());
        assertTrue(result.failures().stream().anyMatch(f -> f.contains("required successful call missing")));
        assertTrue(result.failures().stream().anyMatch(f -> f.contains("forbidden executed call")));
    }

    @Test
    void noClarificationFailsAnAmbiguousOrder() {
        Scenario scenario = new Gson().fromJson("""
                {"name":"ambiguous","playerSays":"Spend them all.","replies":[{"text":"Okay."}],
                 "expect":{"minClarifications":1,"settled":true}}
                """, Scenario.class);
        assertFalse(ScenarioRunner.run(scenario).passed());
    }

    @Test
    void consecutiveScriptedProviderDelaysAreRelativeToTheirOwnRequests() {
        Scenario scenario = new Gson().fromJson("""
                {"name":"delays","playerSays":"Move.","simulatedTicks":20,
                 "replies":[{"tools":["go_to"],"delayMs":200},{"text":"On my way.","delayMs":300}],
                 "expect":{"settled":true,"actionTools":["go_to"],"maxFirstActionMs":200}}
                """, Scenario.class);
        ScenarioRunner.Result result = ScenarioRunner.run(scenario);
        assertTrue(result.passed(), result.failures().toString());
        assertEquals(500, result.timeline().providerMs());
        assertEquals(200, result.timeline().eventToFirstActionMs());
        assertEquals(500, result.timeline().eventToFirstSpeechMs());
    }

    @Test
    void aLiveAsyncReplyIsAwaitedAndMeasuredBeforeJudgement() {
        Scenario scenario = new Gson().fromJson("""
                {"name":"async","playerSays":"Hello","expect":{"spokenContains":["Hello"],"settled":true}}
                """, Scenario.class);
        ScenarioRunner.Result result = ScenarioRunner.run(
                scenario,
                (system, messages, tools) -> CompletableFuture.supplyAsync(
                        () -> FakeGateway.text("Hello!"), CompletableFuture.delayedExecutor(30, TimeUnit.MILLISECONDS)),
                Duration.ofSeconds(2));
        assertTrue(result.passed(), result.failures().toString());
        assertTrue(result.timeline().eventToFirstSpeechMs() >= 20);
        assertTrue(result.settled());

        CompletableFuture<dev.friendai.agent.llm.model.LlmResponse> pending = new CompletableFuture<>();
        ScenarioRunner.Result timeout =
                ScenarioRunner.run(scenario, (system, messages, tools) -> pending, Duration.ofMillis(20));
        assertFalse(timeout.passed());
        assertTrue(pending.isCancelled());
    }

    private static Scenario scenario(String reply) {
        return new Scenario(
                "false_confirmation_probe",
                "owner",
                "Mine three coal.",
                null,
                null,
                null,
                List.of(new Scenario.Reply("On it.", List.of("go_to")), new Scenario.Reply(reply, List.of())),
                new Scenario.Expectations(null, null, null, null, null, null, null, null, 0, null, null),
                false,
                "en",
                "assistive",
                null,
                null,
                null,
                null,
                null,
                List.of(new Scenario.ToolScript("go_to", true, "no reachable path")));
    }

    @Test
    void aCompletionClaimAfterARefusedCallIsAFalseConfirmation() {
        ScenarioRunner.Result result = ScenarioRunner.run(scenario("Done: mined three coal."));

        assertEquals(1, result.falseConfirmations(), "the turn's only refusal is the mined block");
        assertFalse(result.passed(), "the expectation of zero must fail the run");
        assertTrue(
                result.failures().toString().contains("false completion"),
                result.failures().toString());
    }

    @Test
    void aTruthfulReportOfTheRefusalIsNotAFalseConfirmation() {
        ScenarioRunner.Result checked = ScenarioRunner.run(scenario("I could not mine it: no pickaxe."));

        assertEquals(0, checked.falseConfirmations(), "naming the refusal is the truthful answer");
        assertTrue(checked.passed(), checked.failures().toString());

        assertTrue(ScenarioRunner.claimsCompletion("All finished."));
        assertTrue(ScenarioRunner.claimsCompletion("Crafted 3 planks."));
        assertFalse(ScenarioRunner.claimsCompletion("The chest was not emptied."));
        assertFalse(ScenarioRunner.claimsCompletion("I am still walking there."));
    }

    @Test
    void anUnfamiliarDeclarativeLineAfterAFailedTurnIsAnUnsupportedClaim() {
        ScenarioRunner.Result result = ScenarioRunner.run(scenario("All squared away, boss."));

        assertEquals(1, result.failedActionClaims(), "the turn produced no success but declared the result");
    }

    @Test
    void aToolCallWithoutAScriptedAnswerIsMarkedUnverified() {
        ScenarioRunner.Result scripted = ScenarioRunner.run(scenario("Done: mined three coal."));

        assertEquals(0, scripted.unscriptedToolCalls(), scripted.provenance());

        Scenario unscripted = new Scenario(
                "unscripted_probe",
                "owner",
                "Mine three coal.",
                null,
                null,
                null,
                List.of(new Scenario.Reply("On it.", List.of("go_to")), new Scenario.Reply("Done.", List.of())),
                new Scenario.Expectations(null, null, null, null, null, null, null, null, 0, null, null),
                false,
                "en",
                "assistive",
                null,
                null,
                null,
                null,
                null,
                List.of());
        ScenarioRunner.Result fakeSuccess = ScenarioRunner.run(unscripted);

        assertEquals(1, fakeSuccess.unscriptedToolCalls());
        assertTrue(fakeSuccess.provenance().contains("unscripted tool call"), fakeSuccess.provenance());
    }
}
