package dev.friendai.agent.turn;

import static dev.friendai.testutil.FakeGateway.call;
import static dev.friendai.testutil.FakeGateway.calls;
import static dev.friendai.testutil.FakeGateway.text;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.Role;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.plan.PlanProposal;
import dev.friendai.agent.plan.PlanSubject;
import dev.friendai.agent.plan.PlannerInput;
import dev.friendai.agent.route.PlannerMode;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.foundation.conversation.Audience;
import dev.friendai.testutil.FakeGateway;
import dev.friendai.testutil.FakeToolExecutor;
import dev.friendai.testutil.ManualScheduler;
import dev.friendai.testutil.RecordingSpeaker;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class FreeTimeShiftEventTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private static BrainEvent.FreeTimeShift event() {
        return new BrainEvent.FreeTimeShift(
                List.of("- GEAR: gear for stage STONE: missing stone pickaxe (urgency 55)"),
                "Development: stage STONE; missing stone pickaxe",
                List.of("chop wood: ok, 16 logs"),
                List.of("mine_blocks failed: no pickaxe"),
                "focus on food");
    }

    @Test
    void promptLineListsAgendaAndAsksForOneCall() {
        String line = event().toPromptLine();
        assertTrue(line.startsWith("[event] free time: you decide what to do next."), line);
        assertTrue(line.contains("Think several steps ahead"), line);
        assertTrue(line.contains("Agenda:\n- GEAR: gear for stage STONE"), line);
        assertTrue(line.contains("Development: stage STONE"), line);
        assertTrue(line.contains("Recent shifts:\n- chop wood: ok, 16 logs"), line);
        assertTrue(line.contains("Lessons:\n- mine_blocks failed: no pickaxe"), line);
        assertTrue(line.contains("Owner wish: focus on food"), line);
        assertTrue(
                line.contains("Call choose_activity exactly once with one concrete activity and the agenda need it "
                        + "serves, or reply exactly [silent] if nothing is worth doing."),
                line);
        assertTrue(
                line.endsWith("Free time happens on its own: the owner is not a destination. Never walk to them, "
                        + "and do not put approaching or following the owner into the plan."),
                line);
    }

    @Test
    void emptySectionsAreLeftOut() {
        String line = new BrainEvent.FreeTimeShift(List.of(), "Development: stage WOOD", List.of(), List.of(), "")
                .toPromptLine();
        assertTrue(
                !line.contains("Recent shifts:") && !line.contains("Lessons:") && !line.contains("Owner wish:"), line);
    }

    @Test
    void theShiftTurnRunsChooseActivityAsTheOwner() {
        FakeGateway gateway = new FakeGateway();
        FakeToolExecutor tools = new FakeToolExecutor().offers("choose_activity");
        ManualScheduler scheduler = new ManualScheduler();
        CompanionBrain brain = brain(gateway, tools, scheduler, true);
        gateway.enqueue(calls("", call("c1", "choose_activity")));
        gateway.enqueue(text("[silent]"));
        brain.post(event());
        assertTrue(
                gateway.requests.get(0).tools().stream()
                        .anyMatch(spec -> spec.name().equals("choose_activity")),
                "a pending choice offers choose_activity");
        assertEquals(List.of("choose_activity"), tools.executed);
        assertEquals(AccessLevel.OWNER, tools.executeAccess.get(0));
        assertEquals(1, gateway.requests.size(), "a chosen activity ends the director turn: one request");
    }

    @Test
    void aSettledChoicePromptSaysNothingIsWaiting() {
        String line = event().toPromptLine(false);
        assertTrue(line.contains("No free-time activity is waiting to be chosen now"), line);
        assertTrue(line.contains("Do not call choose_activity"), line);
        assertFalse(line.contains("Call choose_activity exactly once"), line);
    }

    @Test
    void aSettledFreeTimeShiftDoesNotOfferOrRunChooseActivity() {
        FakeGateway gateway = new FakeGateway();
        FakeToolExecutor tools = new FakeToolExecutor().offers("choose_activity", "request_tools", "stay");
        ManualScheduler scheduler = new ManualScheduler();
        CompanionBrain brain = brain(gateway, tools, scheduler, false);
        gateway.enqueue(calls("", call("c1", "choose_activity")));
        gateway.enqueue(text("[silent]"));

        brain.post(event());

        assertTrue(tools.executed.isEmpty(), "a settled choice must not run choose_activity: " + tools.executed);
        FakeGateway.Request first = gateway.requests.get(0);
        assertFalse(
                first.tools().stream().anyMatch(spec -> spec.name().equals("choose_activity")),
                "a settled shift offers no choose_activity schema: " + names(first.tools()));
        String prompt = first.messages().stream()
                .map(Message::text)
                .filter(Objects::nonNull)
                .collect(Collectors.joining("\n"));
        assertTrue(prompt.contains("No free-time activity is waiting to be chosen now"), prompt);
        assertFalse(prompt.contains("Call choose_activity exactly once"), prompt);
        Message refused = toolResult(gateway.requests.get(1));
        assertTrue(refused.text().contains("not offered"), refused.text());
        assertTrue(refused.text().contains("already started a shift"), refused.text());
        assertFalse(
                refused.text().contains("request_tools"),
                "a settled choice is not unlocked by a group: " + refused.text());
        assertEquals(2, gateway.requests.size(), "the model answers once after the refusal");
    }

    @Test
    void requestToolsCannotUnlockChooseActivityOutsideAPendingShift() {
        FakeGateway gateway = new FakeGateway();
        FakeToolExecutor tools = new FakeToolExecutor().offers("choose_activity", "request_tools", "stay");
        ManualScheduler scheduler = new ManualScheduler();
        CompanionBrain brain = brain(gateway, tools, scheduler, false);
        brain.setAgentSettings(
                () -> new AgentSettings(true, AgentSettings.Initiative.ASSISTIVE, 3, 30, 0, 20, PlannerMode.AUTO));
        JsonObject args = new JsonObject();
        args.addProperty("group", "autonomy");
        gateway.enqueue(calls("", new ToolCall("r1", "request_tools", args, args.toString(), null)));
        gateway.enqueue(text("ok"));

        brain.post(new BrainEvent.WorldNotice("the furnace is done"));

        assertFalse(
                gateway.requests.get(0).tools().stream()
                        .anyMatch(spec -> spec.name().equals("choose_activity")),
                "an ordinary event turn does not start with choose_activity: "
                        + names(gateway.requests.get(0).tools()));
        assertFalse(
                gateway.requests.get(1).tools().stream()
                        .anyMatch(spec -> spec.name().equals("choose_activity")),
                "request_tools cannot make a settled choice available: "
                        + names(gateway.requests.get(1).tools()));
        Message result = toolResult(gateway.requests.get(1));
        assertTrue(result.text().contains("tools unlocked: autonomy"), result.text());
        assertTrue(result.text().contains("choose_activity is unavailable"), result.text());
        assertFalse(result.text().contains("(choose_activity"), result.text());
        assertEquals(2, gateway.requests.size());
    }

    private static CompanionBrain brain(
            FakeGateway gateway, FakeToolExecutor tools, ManualScheduler scheduler, boolean choicePending) {
        CompanionBrain brain = new CompanionBrain(
                () -> new Persona("Friendai", "friendly", "auto"),
                () -> new BrainSettings(8, 30, 0, 5_000),
                () -> gateway,
                tools,
                () -> "state",
                new RecordingSpeaker(),
                scheduler,
                AccessResolver.of(OWNER, p -> false));
        brain.setPlannerPort(new PlannerPort() {
            @Override
            public boolean freeTimeChoicePending() {
                return choicePending;
            }

            @Override
            public Optional<PlannerInput> inputFor(PlanSubject subject, Caller caller, String failure) {
                return Optional.empty();
            }

            @Override
            public CompletableFuture<PlanProposal> propose(PlannerInput input) {
                return CompletableFuture.failedFuture(new IllegalStateException("no planner"));
            }

            @Override
            public ToolResult apply(Caller caller, PlanSubject subject, PlanProposal proposal) {
                return ToolResult.error("no planner");
            }
        });
        return brain;
    }

    private static List<String> names(List<ToolSpec> specs) {
        return specs.stream().map(ToolSpec::name).toList();
    }

    private static Message toolResult(FakeGateway.Request request) {
        return request.messages().stream()
                .filter(message -> message.role() == Role.TOOL)
                .findFirst()
                .orElseThrow();
    }

    @Test
    void aChoiceWithdrawnWhileTheDirectorAnswerIsInFlightEndsWithoutAnotherRequest() {
        FakeGateway gateway = new FakeGateway();
        FakeToolExecutor tools = new FakeToolExecutor().offers("choose_activity");
        tools.results.put(
                "choose_activity",
                new ArrayDeque<>(List.of(ToolResult.error("no free-time activity is waiting to be chosen"))));
        ManualScheduler scheduler = new ManualScheduler();
        int[] checks = {0};
        CompanionBrain brain = new CompanionBrain(
                () -> new Persona("Friendai", "friendly", "auto"),
                () -> new BrainSettings(8, 30, 0, 5_000),
                () -> gateway,
                tools,
                () -> "state",
                new RecordingSpeaker(),
                scheduler,
                AccessResolver.of(OWNER, p -> false));
        brain.setPlannerPort(new PlannerPort() {
            @Override
            public boolean freeTimeChoicePending() {
                // Pending when the director turn starts; the owner withdrew it while the answer was in flight.
                return checks[0]++ == 0;
            }

            @Override
            public Optional<PlannerInput> inputFor(PlanSubject subject, Caller caller, String failure) {
                return Optional.empty();
            }

            @Override
            public CompletableFuture<PlanProposal> propose(PlannerInput input) {
                return CompletableFuture.failedFuture(new IllegalStateException("no planner"));
            }

            @Override
            public ToolResult apply(Caller caller, PlanSubject subject, PlanProposal proposal) {
                return ToolResult.error("no planner");
            }
        });
        gateway.enqueue(calls("", call("c1", "choose_activity")));
        gateway.enqueue(text("must not be requested"));

        brain.post(event());

        assertEquals(List.of("choose_activity"), tools.executed, "the stale choice ran once and failed");
        assertEquals(1, gateway.requests.size(), "no paid retry after the pending choice was withdrawn");
    }

    @Test
    void speechIsDroppedWhileTheOwnerIsAway() {
        RecordingSpeaker inner = new RecordingSpeaker();
        boolean[] online = {false};
        Speaker quiet = new OwnerPresentSpeaker(inner, () -> online[0]);
        assertFalse(quiet.canDeliver());
        quiet.say("hello", OWNER);
        quiet.say("plain");
        assertTrue(inner.said.isEmpty(), "nobody to talk to: " + inner.said);
        online[0] = true;
        assertTrue(quiet.canDeliver());
        quiet.say("hello", OWNER);
        assertEquals(List.of("hello"), inner.said);
    }

    @Test
    void streamedSpeechFollowsTheOwnerPresenceToo() {
        RecordingSpeaker inner = new RecordingSpeaker();
        boolean[] online = {false};
        Speaker quiet = new OwnerPresentSpeaker(inner, () -> online[0]);
        quiet.streamSentence(7, 7, 0, "hello", true, OWNER);
        assertTrue(inner.streamed.isEmpty(), "nobody to talk to: " + inner.streamed);
        online[0] = true;
        quiet.streamSentence(7, 7, 0, "hello", true, OWNER);
        assertEquals(
                List.of(new RecordingSpeaker.Streamed(7, 7, 0, "hello", true, Audience.NEARBY, OWNER)), inner.streamed);
    }
}
