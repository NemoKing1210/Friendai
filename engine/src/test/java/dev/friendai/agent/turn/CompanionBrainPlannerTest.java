package dev.friendai.agent.turn;

import static dev.friendai.testutil.FakeGateway.call;
import static dev.friendai.testutil.FakeGateway.calls;
import static dev.friendai.testutil.FakeGateway.text;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.friendai.agent.goal.Goal;
import dev.friendai.agent.goal.GoalStatus;
import dev.friendai.agent.goal.GoalView;
import dev.friendai.agent.goal.RiskClass;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.Role;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.plan.PlanFailure;
import dev.friendai.agent.plan.PlanProposal;
import dev.friendai.agent.plan.PlanSubject;
import dev.friendai.agent.plan.PlannerException;
import dev.friendai.agent.plan.PlannerInput;
import dev.friendai.agent.recover.FailureHandler;
import dev.friendai.agent.route.PlannerMode;
import dev.friendai.execution.queue.GuardAction;
import dev.friendai.execution.queue.PlanDefinition;
import dev.friendai.execution.queue.PlanNode;
import dev.friendai.execution.queue.QueuedStep;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.foundation.companion.TurnPhase;
import dev.friendai.testutil.FakeGateway;
import dev.friendai.testutil.FakeToolExecutor;
import dev.friendai.testutil.ManualScheduler;
import dev.friendai.testutil.RecordingSpeaker;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CompanionBrainPlannerTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final String BUILD_AND_BRING = "build a house and bring iron";

    /** Records what the brain asks of the planner and answers from a scripted future. */
    private static final class FakePort implements PlannerPort {
        final List<String> failures = new ArrayList<>();
        final List<Caller> appliedFor = new ArrayList<>();
        final List<PlanSubject> subjects = new ArrayList<>();
        final List<PlannerInput> proposed = new ArrayList<>();
        final List<java.util.function.BooleanSupplier> cancellation = new ArrayList<>();
        final List<String> blockedReasons = new ArrayList<>();
        boolean hasGoal = true;
        boolean owned = true;
        Optional<PlannerPort.Refusal> refusal = Optional.empty();
        /** Plans that are still queued; empty means every plan the fake is asked about is owned. */
        final Set<Long> ownedPlans = new HashSet<>();

        @Override
        public boolean ownsPlan(long planId) {
            return owned && (ownedPlans.isEmpty() || ownedPlans.contains(planId));
        }

        CompletableFuture<PlanProposal> answer = CompletableFuture.completedFuture(proposal());
        ToolResult applyResult = ToolResult.ok("plan #5 added: 1 jobs");

        @Override
        public Optional<PlannerPort.Refusal> preflight(PlanSubject subject, Caller caller) {
            return refusal;
        }

        @Override
        public Optional<PlannerInput> inputFor(PlanSubject subject, Caller caller, String failure) {
            failures.add(failure);
            subjects.add(subject);
            if (!hasGoal && subject instanceof PlanSubject.ActiveGoal) {
                return Optional.empty();
            }
            Goal goal = new Goal(1, "house", List.of(), GoalStatus.ACTIVE, 0, 0, List.of(), 0, false);
            return Optional.of(PlannerInput.promptOnly(goal, "w", "t", "", Optional.empty(), List.of(), failure));
        }

        @Override
        public CompletableFuture<PlanProposal> propose(PlannerInput input) {
            proposed.add(input);
            return answer;
        }

        @Override
        public CompletableFuture<PlanProposal> propose(
                PlannerInput input, java.util.function.BooleanSupplier cancelled) {
            cancellation.add(cancelled);
            return propose(input);
        }

        @Override
        public ToolResult apply(Caller caller, PlanSubject subject, PlanProposal proposal) {
            appliedFor.add(caller);
            return applyResult;
        }

        @Override
        public void blocked(Caller caller, PlanSubject subject, String reason) {
            blockedReasons.add(reason);
        }
    }

    private static PlanProposal proposal() {
        PlanDefinition plan = new PlanDefinition(List.of(new PlanNode.Action(
                new QueuedStep("noop", new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of()))));
        return new PlanProposal(plan, new JsonArray(), "gather first, then build", "a finished house");
    }

    private FakeGateway gateway;
    private FakeToolExecutor tools;
    private RecordingSpeaker speaker;
    private FakePort port;
    private ManualScheduler scheduler;
    private CompanionBrain brain;

    @BeforeEach
    void setUp() {
        gateway = new FakeGateway();
        tools = new FakeToolExecutor()
                .offers("queue_add", "set_goal", "mine_blocks", "stay", "request_plan", "request_tools");
        speaker = new RecordingSpeaker();
        port = new FakePort();
        scheduler = new ManualScheduler();
        brain = new CompanionBrain(
                () -> new Persona("Friendai", "friendly", "auto"),
                () -> new BrainSettings(8, 30, 0, 0),
                () -> gateway,
                tools,
                () -> "state",
                speaker,
                scheduler,
                AccessResolver.of(OWNER, new HashSet<UUID>()::contains));
        brain.setPlannerPort(port);
    }

    @Test
    void anUnpatchableFrameHasAnExplicitFallbackWithoutBuildingInputOrCallingThePlanner() {
        port.refusal = Optional.of(new PlannerPort.Refusal(
                "structured-plan-not-patchable",
                "Keep plan #3; fix the cause, then use queue_edit action=retry on job #4."));
        List<PlannerAttempt> attempts = new ArrayList<>();
        brain.setObserver(new BrainObserver() {
            @Override
            public void onPlannerAttempt(PlannerAttempt attempt) {
                attempts.add(attempt);
            }
        });
        gateway.enqueue(text("The path is blocked."));
        brain.post(new BrainEvent.PlanBlocked(3, "deliver tools", 4, "give_items", "no route", 2));

        assertTrue(port.subjects.isEmpty(), "input creation must not spend the replan budget");
        assertTrue(port.proposed.isEmpty(), "an impossible patch must not cost a provider request");
        assertEquals("structured-plan-not-patchable", attempts.getFirst().failureCode());
        assertTrue(gateway.requests.getFirst().system().contains("Keep plan #3; fix the cause"));
        assertTrue(gateway.requests.getFirst().system().contains("queue_edit action=retry on job #4"));
    }

    @Test
    void plannerTurnHistoryStaysInTheOwnerConversation() {
        UUID guest = UUID.fromString("00000000-0000-0000-0000-000000000002");
        gateway.enqueue(calls("", call("g1", "set_goal")));
        gateway.enqueue(text("PLANNER_REPLY"));
        gateway.enqueue(text("guest reply"));
        brain.post(said(BUILD_AND_BRING));
        brain.post(new BrainEvent.PlayerSaid(guest, "Bob", "GUEST_LINE", BrainEvent.Source.CHAT));
        List<Message> messages = gateway.requests.get(2).messages();
        assertEquals("[Bob (guest)]: GUEST_LINE", messages.getLast().text());
        assertFalse(
                messages.stream()
                        .anyMatch(m ->
                                m.text().contains("PLANNER_REPLY") || m.text().contains(BUILD_AND_BRING)),
                "a planner turn's owner history must not reach a guest request");
    }

    @Test
    void plannerAlwaysConsultsOnASimpleActionableOrder() {
        plannerMode(PlannerMode.ALWAYS);
        gateway.enqueue(text("On it."));

        brain.post(said("mine some iron"));

        assertEquals(1, port.proposed.size(), "always plans an actionable order, however simple");
        assertTrue(port.subjects.get(0) instanceof PlanSubject.OwnerOrder, "the order is the subject");
    }

    @Test
    void aModelPlanRequestAcknowledgesWhileThePlannerIsHeldThenResumesWithThePlan() {
        port.answer = new CompletableFuture<>();
        gateway.enqueue(calls("", planRequest("p1", false)));
        var reply = gateway.enqueuePending();
        gateway.enqueue(text("Running it."));
        brain.post(said("do something complex"));

        // The first request is answered with the plan request; a words-only step asks for the acknowledgement.
        assertEquals(TurnPhase.WAITING_REPLY, brain.turnPhase(), "the acknowledgement waits for the model");
        assertEquals(1, port.proposed.size(), "the planner is asked once");
        assertTrue(
                gateway.requests.get(1).system().contains("nothing has started yet"),
                "the ack step says nothing started");
        assertTrue(port.appliedFor.isEmpty(), "no plan is delivered while the planner is held");

        reply.complete(text("Let me work that out."));
        assertEquals(TurnPhase.PLANNING, brain.turnPhase(), "the detached planner is still pending after the ack");
        assertEquals(List.of("Let me work that out."), speaker.said);
        assertTrue(port.appliedFor.isEmpty(), "the held planner still has no plan");

        port.answer.complete(proposal());
        assertEquals(1, port.appliedFor.size(), "the held proposal still starts through the planner port");
        assertEquals(List.of("Let me work that out.", "Running it."), speaker.said);
        assertEquals(TurnPhase.IDLE, brain.turnPhase());
    }

    @Test
    void aStoppedPlanRequestLeavesNoPhaseBehind() {
        port.answer = new CompletableFuture<>();
        gateway.enqueue(calls("", planRequest("p1", false)));
        var reply = gateway.enqueuePending();
        brain.post(said("do something complex"));
        assertTrue(brain.isThinking(), "waiting for the acknowledgement while the planner is held");

        brain.cancel();
        // A late proposal must not restore a phase the owner already stopped.
        reply.complete(text("Working it out."));
        port.answer.complete(proposal());

        assertEquals(TurnPhase.IDLE, brain.turnPhase());
        assertTrue(port.appliedFor.isEmpty());
        assertTrue(speaker.said.isEmpty(), "a stopped acknowledgement is not delivered");
        assertFalse(brain.hasPendingWork());
    }

    @Test
    void aPlannerFallbackWaitsForTheReplyToo() {
        port.answer = CompletableFuture.failedFuture(new IllegalStateException("no plan"));
        gateway.enqueue(calls("", planRequest("p1", false)));
        var reply = gateway.enqueuePending();
        brain.post(said("do something complex"));

        assertEquals(TurnPhase.WAITING_REPLY, brain.turnPhase(), "a fallback hands the turn back to the model");
        assertTrue(port.proposed.size() == 1, "the planner was really consulted once");

        reply.complete(text("I will do it myself."));
        assertEquals(TurnPhase.IDLE, brain.turnPhase());
    }

    @Test
    void aHeldModelRequestIsTheReplyWaitAndAFinishedTurnIsIdle() {
        var reply = gateway.enqueuePending();
        brain.post(said("mine some stone"));

        assertEquals(TurnPhase.WAITING_REPLY, brain.turnPhase(), "the turn waits for the model");

        reply.complete(text("Done."));
        assertEquals(TurnPhase.IDLE, brain.turnPhase(), "a delivered reply ends the turn");
        assertEquals(List.of("Done."), speaker.said);
    }

    @Test
    void heldPlannerAcknowledgesTheOwnerBeforeDeliveringAndAppliesAsAFollowUp() {
        port.answer = new CompletableFuture<>();
        List<String> events = new ArrayList<>();
        brain.setObserver(new BrainObserver() {
            @Override
            public void onReply(Caller caller, String text) {
                events.add("reply:" + text);
            }

            @Override
            public void onPlannerAttempt(PlannerAttempt attempt) {
                if ("delivered".equals(attempt.disposition())) {
                    events.add("delivered:" + attempt.planId());
                }
            }
        });
        gateway.enqueue(calls("Let me work that out.", planRequest("p1", false)));
        gateway.enqueue(text("Starting on it."));

        brain.post(said("do something complex"));

        assertEquals(List.of("Let me work that out."), speaker.said, "the acknowledgement is the first reply");
        assertEquals(TurnPhase.PLANNING, brain.turnPhase(), "the detached planner is still pending");

        assertFalse(brain.isThinking());
        assertTrue(port.appliedFor.isEmpty(), "the plan is not delivered while the planner is held");
        assertEquals(List.of("reply:Let me work that out."), events);

        scheduler.advance(80_000);
        assertTrue(port.appliedFor.isEmpty(), "an 80 s planner hold still has delivered no plan");
        assertEquals(1, speaker.said.size(), "nothing else is spoken during the hold");

        port.answer.complete(proposal());

        assertEquals(1, port.appliedFor.size(), "the held proposal still starts through the planner port");
        assertEquals(
                1,
                port.subjects.stream()
                        .filter(PlanSubject.OwnerOrder.class::isInstance)
                        .count(),
                "the planner was asked for the owner's order");
        assertEquals(List.of("Let me work that out.", "Starting on it."), speaker.said);
        assertTrue(
                events.indexOf("reply:Let me work that out.") < events.indexOf("delivered:5"),
                "the owner heard the acknowledgement before the plan was delivered: " + events);
        assertEquals(2, gateway.requests.size(), "the follow-up turn is the only extra request");
        assertTrue(
                gateway.requests.get(1).messages().stream()
                        .anyMatch(m -> m.text() != null
                                && m.text().contains("Steps are ready to run (plan #5 added: 1 jobs)")),
                "the follow-up turn carries the planner result note: "
                        + gateway.requests.get(1).messages());
    }

    @Test
    void cancellingWhileAHeldPlannerIsDetachedDiscardsTheLateProposal() {
        port.answer = new CompletableFuture<>();
        gateway.enqueue(calls("Working it out.", planRequest("p1", false)));

        brain.post(said("do something complex"));
        assertEquals(List.of("Working it out."), speaker.said);

        brain.cancel();
        assertTrue(port.cancellation.getFirst().getAsBoolean(), "the detached planner sees the cancellation");
        port.answer.complete(proposal());

        assertTrue(port.appliedFor.isEmpty(), "a late proposal after stop never queues anything");
        assertEquals(List.of("Working it out."), speaker.said, "no follow-up line is spoken after stop");
        assertEquals(1, gateway.requests.size(), "no follow-up turn runs after stop");
        assertFalse(brain.hasPendingWork());
    }

    @Test
    void anOwnerCorrectionCancelsAHeldDetachedPlanner() {
        port.answer = new CompletableFuture<>();
        gateway.enqueue(calls("Working it out.", planRequest("p1", false)));

        brain.post(said("do something complex"));
        assertEquals(List.of("Working it out."), speaker.said);

        gateway.enqueue(text("Sandstone it is."));
        brain.post(said("No, build it out of sandstone"));

        assertTrue(port.answer.isCancelled(), "the correction cancels the detached planner future");
        port.answer.complete(proposal());
        assertTrue(port.appliedFor.isEmpty(), "the corrected order's late proposal never applies");
        assertEquals(List.of("Working it out.", "Sandstone it is."), speaker.said);
    }

    @Test
    void aDetachedShowOnlyProposalIsDroppedWhenTheOwnerMovesOn() {
        port.answer = new CompletableFuture<>();
        gateway.enqueue(calls("Drafting it.", planRequest("p1", true)));

        brain.post(said("make a plan for a house"));
        assertEquals(List.of("Drafting it."), speaker.said);

        gateway.enqueue(text("Gathering logs."));
        brain.post(said("Bring me some oak logs."));
        port.answer.complete(proposal());

        assertTrue(
                brain.pendingPlanId(OWNER).isEmpty(), "the proposal from the earlier request is no longer approvable");
        assertEquals(List.of("Drafting it.", "Gathering logs."), speaker.said);
        assertEquals(2, gateway.requests.size(), "the stale proposal opens no follow-up turn");
    }

    @Test
    void plannerOffNeverConsultsEvenForAComplexOrder() {
        plannerMode(PlannerMode.OFF);
        gateway.enqueue(text("I will do it myself."));

        brain.post(said(BUILD_AND_BRING));

        assertTrue(port.proposed.isEmpty(), "off suppresses the planner the brain would otherwise ask");
        assertTrue(port.failures.isEmpty());
        assertEquals(1, gateway.requests.size(), "the model answers without a plan");
    }

    private void plannerMode(PlannerMode mode) {
        AgentSettings defaults = AgentSettings.DEFAULTS;
        brain.setAgentSettings(() -> new AgentSettings(
                defaults.toolRouting(),
                defaults.initiative(),
                defaults.maxReplans(),
                defaults.goalTickSec(),
                defaults.promptBudget(),
                defaults.plannerTimeoutSec(),
                mode));
    }

    private static BrainEvent said(String text) {
        return new BrainEvent.PlayerSaid(OWNER, "Steve", text, BrainEvent.Source.CHAT);
    }

    private void activeGoal() {
        brain.setGoalSource(caller -> new GoalView("house", List.of(), "plan #5 active", "", RiskClass.CAREFUL));
    }

    @Test
    void plannerNoteIsShownOnlyOnce() {
        plannerMode(PlannerMode.ALWAYS);
        gateway.enqueue(calls("", call("s1", "stay")));
        gateway.enqueue(text("Done."));
        brain.post(said(BUILD_AND_BRING));
        assertTrue(gateway.requests.get(0).system().contains("Internal instruction"));
        assertFalse(
                gateway.requests.get(1).system().contains("Internal instruction"),
                "the note is consumed by one request");
    }

    @Test
    void aModelSetGoalAcrossStepsDoesNotConsultThePlanner() {
        gateway.enqueue(calls("", call("g1", "set_goal")));
        gateway.enqueue(calls("", call("g2", "set_goal")));
        gateway.enqueue(text("Done."));
        brain.post(said("mine some stone"));
        assertTrue(port.failures.isEmpty(), "a goal the model sets is not planned by the planner");
        assertEquals(3, gateway.requests.size());
    }

    @Test
    void modelThatQueuedItsOwnPlanSkipsThePlanner() {
        gateway.enqueue(calls("", call("g1", "set_goal"), call("q1", "queue_add")));
        gateway.enqueue(text("Queued."));
        brain.post(said("mine some stone"));
        assertTrue(port.failures.isEmpty());
    }

    @Test
    void aPlanQueuedEarlyEndsTheTurnWithoutThePlanner() {
        tools.results.put("queue_add", new ArrayDeque<>(List.of(ToolResult.ok("plan #7 added: 1 jobs"))));
        gateway.enqueue(calls("", call("q1", "queue_add")));
        gateway.enqueue(text("Queued."));

        brain.post(said("mine some stone"));

        assertTrue(port.failures.isEmpty(), "the turn already queued its plan");
        assertEquals(1, gateway.requests.size(), "a direct owner order acknowledges locally without a follow-up");
        assertTrue(speaker.said.isEmpty(), "no model prose was written");
        assertEquals(1, speaker.messages.size(), "the composed plan_queued line acknowledges the order");
        assertEquals("friendai.agent.plan_queued", speaker.messages.getFirst().key());
    }

    @Test
    void aPlanQueuedInTheSameResponseSuppressesThePlanner() {
        gateway.enqueue(calls("Queued the plan.", call("g1", "set_goal"), call("q1", "queue_add")));
        brain.post(said("mine some stone"));

        assertTrue(port.failures.isEmpty(), "set_goal after queue_add does not ask for a second plan");
        assertEquals(1, gateway.requests.size());
    }

    @Test
    void aPreTurnPlanIsShownOnceWithTheDoNotDuplicateRule() {
        plannerMode(PlannerMode.ALWAYS);
        gateway.enqueue(text("Running it."));

        brain.post(said(BUILD_AND_BRING));

        assertEquals(1, gateway.requests.size(), "the queued plan needs no extra request");
        String system = gateway.requests.get(0).system();
        assertTrue(system.contains("Steps are ready to run (plan #5 added: 1 jobs)"), system);
        assertTrue(system.contains("Follow them and do not add duplicates"), system);
        assertTrue(
                system.contains("If the planner already queued the work, use it and do not add a duplicate"), system);
        assertEquals(OWNER, port.appliedFor.get(0).uuid());
        assertEquals(AccessLevel.OWNER, port.appliedFor.get(0).access(), "applied with the turn caller's access");
    }

    @Test
    void goal_with_a_failed_queue_add_does_not_consult_the_planner() {
        tools.results.put("queue_add", new ArrayDeque<>(List.of(ToolResult.error("Invalid arguments for queue_add"))));
        gateway.enqueue(calls("", call("g1", "set_goal"), call("q1", "queue_add")));
        gateway.enqueue(text("I will plan it myself."));

        brain.post(said("make me and yourself stone tools"));

        assertTrue(port.failures.isEmpty(), "a failed model queue_add must not ask the planner for a plan");
        assertEquals(2, gateway.requests.size());
        assertTrue(
                gateway.requests.get(1).messages().stream()
                        .anyMatch(message -> message.text().contains("Invalid arguments for queue_add")),
                "the queue_add error reaches the model's next request");
    }

    @Test
    void simpleRequestNeverConsultsThePlanner() {
        gateway.enqueue(text("Ok."));
        brain.post(said("mine some stone"));
        assertTrue(port.failures.isEmpty());
    }

    @Test
    void stopWhilePlanningDropsTheProposalSilently() {
        plannerMode(PlannerMode.ALWAYS);
        port.answer = new CompletableFuture<>();
        brain.post(said(BUILD_AND_BRING));
        assertTrue(brain.isThinking(), "waiting for the planner");
        assertEquals(0, gateway.requests.size(), "the model is not asked while the planner works");
        brain.cancel();
        port.answer.complete(proposal());
        assertTrue(port.appliedFor.isEmpty(), "nothing is queued after a stop");
        assertEquals(0, gateway.requests.size(), "no model request after a stop");
        assertTrue(speaker.said.isEmpty());
        assertFalse(brain.isThinking());
    }

    @Test
    void failureWhilePlanningReachesTheModelBeforeApplyingTheProposal() {
        plannerMode(PlannerMode.ALWAYS);
        port.answer = new CompletableFuture<>();
        gateway.enqueue(text("The route is blocked."));
        brain.post(said(BUILD_AND_BRING));
        brain.post(new BrainEvent.TaskFinished(7, "go_to", false, "no safe route"));
        port.answer.complete(proposal());

        assertTrue(port.appliedFor.isEmpty());
        assertEquals(1, gateway.requests.size());
        assertTrue(gateway.requests.getFirst().messages().stream()
                .anyMatch(message -> message.text().contains("go_to failed: no safe route")));
        assertEquals(List.of("The route is blocked."), speaker.said);
    }

    @Test
    void aPlannedTurnRecordsItsRouteAndPlannerAnswer() {
        plannerMode(PlannerMode.ALWAYS);
        List<String> recorded = new ArrayList<>();
        brain.setObserver(new BrainObserver() {
            @Override
            public void onRouteDecision(dev.friendai.agent.route.RouteDecision decision) {
                recorded.add("route:" + decision.planning().need() + ":"
                        + decision.planning().subject().getClass().getSimpleName());
            }

            @Override
            public void onPlannerAttempt(PlannerAttempt attempt) {
                recorded.add("plan:" + attempt.disposition() + ":" + attempt.planId());
            }
        });
        gateway.enqueue(text("On it."));

        brain.post(said("build a house and bring iron"));

        assertEquals(
                List.of("route:REQUIRED:OwnerOrder", "plan:request:0", "plan:delivered:5"),
                recorded,
                "one routing record and the planner's start and outcome");
    }

    @Test
    void aStoppedTurnTellsThePlannerItWasCancelled() {
        plannerMode(PlannerMode.ALWAYS);
        port.answer = new CompletableFuture<>();
        brain.post(said(BUILD_AND_BRING));
        assertTrue(!port.cancellation.getFirst().getAsBoolean(), "the planner works while the turn is live");
        brain.cancel();
        assertTrue(port.cancellation.getFirst().getAsBoolean(), "the planner is told the turn was stopped");
    }

    @Test
    void plannerFailureFallsBackToTheModel() {
        plannerMode(PlannerMode.ALWAYS);
        port.answer = CompletableFuture.failedFuture(new IllegalStateException("401 key sk-secret"));
        gateway.enqueue(text("I will do it myself."));
        brain.post(said(BUILD_AND_BRING));
        assertEquals(1, gateway.requests.size());
        String system = gateway.requests.get(0).system();
        assertTrue(system.contains("No steps were prepared (REQUEST_FAILED)"), system);
        assertTrue(system.contains("Work out the next step yourself"), system);
        assertFalse(system.contains("sk-secret"), "gateway details never reach the prompt");
        assertEquals(List.of("I will do it myself."), speaker.said);
    }

    @Test
    void aPlannerFailureWithASilentModelStaysSilentAndKeepsDiagnostics() {
        plannerMode(PlannerMode.ALWAYS);
        port.answer = CompletableFuture.failedFuture(
                new PlannerException(new PlanFailure(PlanFailure.Code.TIMEOUT, "TimeoutException", 1)));
        List<PlannerAttempt> attempts = new ArrayList<>();
        brain.setObserver(new BrainObserver() {
            @Override
            public void onPlannerAttempt(PlannerAttempt attempt) {
                attempts.add(attempt);
            }
        });
        gateway.enqueue(text("[silent]"));

        brain.post(said(BUILD_AND_BRING));

        assertEquals(1, gateway.requests.size(), "the model saw the planner failure and stayed silent");
        assertTrue(speaker.said.isEmpty(), "no model line was spoken");
        assertTrue(speaker.messages.isEmpty(), "no fixed planner failure line is spoken");
        assertTrue(speaker.errors.isEmpty());
        assertTrue(
                attempts.stream()
                        .anyMatch(attempt ->
                                "failed".equals(attempt.disposition()) && "TIMEOUT".equals(attempt.failureCode())),
                "the failure stays in the planner diagnostics: " + attempts);
        assertFalse(brain.isThinking());
    }

    @Test
    void aPlannerFailureRecordsItsDetailBesideTheFailureCode() {
        plannerMode(PlannerMode.ALWAYS);
        port.answer = CompletableFuture.failedFuture(
                new PlannerException(new PlanFailure(PlanFailure.Code.STEPS_INVALID, "step 1: unknown tool 'fly'", 1)));
        List<PlannerAttempt> attempts = new ArrayList<>();
        brain.setObserver(new BrainObserver() {
            @Override
            public void onPlannerAttempt(PlannerAttempt attempt) {
                attempts.add(attempt);
            }
        });
        gateway.enqueue(text("I will do it myself."));

        brain.post(said(BUILD_AND_BRING));

        PlannerAttempt failed = attempts.stream()
                .filter(attempt -> "failed".equals(attempt.disposition()))
                .findFirst()
                .orElseThrow();
        assertEquals("STEPS_INVALID", failed.failureCode());
        assertEquals("step 1: unknown tool 'fly'", failed.facts().get("detail"));
    }

    @Test
    void rejectedPlanIsReportedToTheModelAndItsReasonIsRecorded() {
        plannerMode(PlannerMode.ALWAYS);
        port.applyResult = ToolResult.error("Invalid plan: step 1: unknown tool 'teleport'");
        List<PlannerAttempt> attempts = new ArrayList<>();
        brain.setObserver(new BrainObserver() {
            @Override
            public void onPlannerAttempt(PlannerAttempt attempt) {
                attempts.add(attempt);
            }
        });
        gateway.enqueue(text("Hm."));
        brain.post(said(BUILD_AND_BRING));
        assertTrue(gateway.requests.get(0).system().contains("could not be started"));
        assertTrue(gateway.requests.get(0).system().contains("Work out the next step yourself"));
        PlannerAttempt rejected = attempts.stream()
                .filter(attempt -> "rejected".equals(attempt.failureCode()))
                .findFirst()
                .orElseThrow();
        assertEquals(
                "Invalid plan: step 1: unknown tool 'teleport'",
                rejected.facts().get("reason"),
                "the validation error is recorded beside the rejection");
    }

    @Test
    void failedPlanEventConsultsThePlannerBeforeTheModelAnswers() {
        activeGoal();
        gateway.enqueue(text("[silent]"));
        brain.post(new BrainEvent.PlanBlocked(
                5,
                "house",
                7,
                "build_structure",
                "missing materials",
                3,
                "diagnosis: MISSING_ITEM missing 3 minecraft:iron_ingot"));
        assertEquals(1, port.failures.size());
        assertTrue(port.failures.get(0).contains("missing materials"), port.failures.get(0));
        assertEquals(0, gateway.requests.size(), "an already applied silent repair ends locally");
        assertTrue(speaker.said.isEmpty(), "a silent repair does not speak");
    }

    @Test
    void anAutomaticRepairTurnStaysSilentAndKeepsPlannerLogs() {
        activeGoal();
        List<PlannerAttempt> attempts = new ArrayList<>();
        brain.setObserver(new BrainObserver() {
            @Override
            public void onPlannerAttempt(PlannerAttempt attempt) {
                attempts.add(attempt);
            }
        });
        gateway.enqueue(text("The planner fixed plan #5 with queue_edit."));

        brain.post(new BrainEvent.PlanBlocked(5, "house", 7, "obtain_item", "no coal ore nearby", 3));

        assertEquals(0, gateway.requests.size(), "an already applied silent repair ends locally");
        assertTrue(speaker.said.isEmpty(), "an automatic repair does not speak: " + speaker.said);
        assertTrue(
                attempts.stream().anyMatch(attempt -> "delivered".equals(attempt.disposition())),
                "every planner attempt stays in the logs: " + attempts);
    }

    @Test
    void spentBudgetSkipsThePlannerAndAsksThePlayer() {
        activeGoal();
        gateway.enqueue(text("I am stuck, can you help?"));
        brain.post(new BrainEvent.PlanBlocked(
                5, "house", 7, "build_structure", "can't reach 1 2 3", 3, FailureHandler.BUDGET_SPENT));
        assertTrue(port.failures.isEmpty(), "no replans left");
        assertEquals(List.of("I am stuck, can you help?"), speaker.said);
    }

    @Test
    void aGoalTickPlansOnlyWhenTheGoalHasNoQueuedWork() {
        java.util.concurrent.atomic.AtomicReference<GoalView> view =
                new java.util.concurrent.atomic.AtomicReference<>(new GoalView(
                        "stock the chest",
                        List.of("2 logs missing"),
                        "plan #5 active",
                        "",
                        RiskClass.CAREFUL,
                        "",
                        5,
                        false));
        brain.setGoalSource(caller -> view.get());
        gateway.enqueue(text("Continuing."));
        brain.post(new BrainEvent.GoalTick("stock the chest", List.of("2 logs missing")));
        assertEquals(1, port.proposed.size(), "an unmet goal with no queued work is planned");
        assertTrue(port.subjects.get(0) instanceof PlanSubject.ActiveGoal, "the active goal is the subject");
        view.set(new GoalView(
                "stock the chest", List.of("2 logs missing"), "plan #6 running", "", RiskClass.CAREFUL, "", 5, true));
        gateway.enqueue(text("Continuing."));
        brain.post(new BrainEvent.GoalTick("stock the chest", List.of("2 logs missing")));
        assertEquals(1, port.proposed.size(), "a goal with queued work is not re-planned");
    }

    @Test
    void aBlockerReplyIsRecordedAndTellsTheModelWhatIsMissing() {
        brain.setGoalSource(caller -> new GoalView(
                "get iron", List.of("3 iron ingots"), "plan #5 active", "", RiskClass.CAREFUL, "", 5, false));
        port.answer = CompletableFuture.failedFuture(
                new PlannerException(new PlanFailure(PlanFailure.Code.BLOCKED, "no reachable iron source", 1)));
        gateway.enqueue(text("I can't find iron."));
        brain.post(new BrainEvent.GoalTick("get iron", List.of("3 iron ingots")));

        assertEquals(List.of("no reachable iron source"), port.blockedReasons);
        assertTrue(port.appliedFor.isEmpty(), "a blocker queues no plan");
        assertTrue(
                gateway.requests.getFirst().system().contains("no reachable iron source"),
                "the model is told what the planner named missing");
    }

    @Test
    void aGoalTickWithoutUnmetCriteriaDoesNotPlan() {
        brain.setGoalSource(caller ->
                new GoalView("stock the chest", List.of(), "plan #5 active", "", RiskClass.CAREFUL, "", 5, false));
        gateway.enqueue(text("Ok."));
        brain.post(new BrainEvent.GoalTick("stock the chest", List.of()));
        assertTrue(port.proposed.isEmpty());
    }

    @Test
    void aPlayerStopIsNotAReasonToReplan() {
        activeGoal();
        gateway.enqueue(text("[silent]"));
        brain.post(new BrainEvent.PlanFinished(5, "house", false, "stopped by request"));
        assertTrue(port.failures.isEmpty(), "a stopped plan must not be re-planned");
    }

    @Test
    void aPlanWhoseAuthorityIsGoneIsLeftAlone() {
        activeGoal();
        port.owned = false;
        gateway.enqueue(text("[silent]"));
        brain.post(new BrainEvent.PlanBlocked(6, "errand", 9, "go_to", "can't reach 1 2 3", 1));
        assertTrue(port.failures.isEmpty(), "a plan whose principal no longer holds it is not replanned");
    }

    @Test
    void aBatchNamesTheFirstTroubledPlanThatStillExists() {
        // Plan #3 was cancelled before the batch drained; #5 is still queued and repairable.
        port.ownedPlans.add(5L);
        port.answer = new CompletableFuture<>();
        gateway.enqueue(text("On it."));
        gateway.enqueue(text("[silent]"));
        // Keep the brain busy so both blockers land in one batch; distinct tools and reasons keep them audible.
        brain.post(said(BUILD_AND_BRING));
        brain.post(new BrainEvent.PlanBlocked(3, "house", 7, "go_to", "can't reach 1 2 3", 3));
        brain.post(new BrainEvent.PlanBlocked(5, "house", 7, "build_structure", "missing materials", 3));
        port.answer.complete(proposal());

        assertEquals(
                new PlanSubject.TroubledPlan(5, ""),
                port.subjects.getLast(),
                "the live plan is the subject, not the cancelled one");
        assertEquals(
                1,
                port.subjects.stream()
                        .filter(PlanSubject.TroubledPlan.class::isInstance)
                        .count(),
                "one consultation, and it is the live plan");
    }

    @Test
    void failedPlanWithoutAGoalIsStillReplanned() {
        port.hasGoal = false;
        gateway.enqueue(text("[silent]"));
        brain.post(new BrainEvent.PlanBlocked(5, "house", 7, "build_structure", "missing materials", 3));
        assertEquals(1, port.failures.size(), "a troubled plan is replanned without an active goal");
        assertEquals(1, port.appliedFor.size(), "the plan subject does not need a goal");
    }

    @Test
    void aPlanWorthyOrderIsPlannedBeforeTheFirstRequest() {
        plannerMode(PlannerMode.ALWAYS);
        gateway.enqueue(text("On it."));
        brain.post(said("build a house and bring iron"));
        assertEquals(1, port.proposed.size(), "the planner is asked before the model");
        assertTrue(port.subjects.get(0) instanceof PlanSubject.OwnerOrder, "the order is the subject");
        assertEquals(1, gateway.requests.size());
        String system = gateway.requests.get(0).system();
        assertTrue(system.contains("plan #5"), system);
        assertTrue(system.contains("do not add duplicates"), system);
    }

    @Test
    void aSimpleOrderDoesNotConsultThePlanner() {
        gateway.enqueue(calls("", call("c1", "mine_blocks")));
        brain.post(said("mine some iron"));
        assertTrue(port.proposed.isEmpty());
        assertTrue(port.failures.isEmpty());
    }

    @Test
    void aFailedPlannerFallsBackToTheModel() {
        plannerMode(PlannerMode.ALWAYS);
        port.answer = CompletableFuture.failedFuture(
                new PlannerException(new PlanFailure(PlanFailure.Code.REQUEST_FAILED, "TIMEOUT", 1)));
        gateway.enqueue(text("I will do it step by step."));
        brain.post(said("build a house and bring iron"));
        assertEquals(1, gateway.requests.size());
        String system = gateway.requests.get(0).system();
        assertTrue(system.contains("No steps were prepared (REQUEST_FAILED)"), system);
        assertTrue(system.contains("Work out the next step yourself"), system);
    }

    @Test
    void aFailedPlannerWithASilentModelStaysSilent() {
        plannerMode(PlannerMode.ALWAYS);
        port.answer = CompletableFuture.failedFuture(
                new PlannerException(new PlanFailure(PlanFailure.Code.TIMEOUT, "TIMEOUT", 1)));
        gateway.enqueue(text("[silent]"));
        brain.post(said("build a house and bring iron"));
        assertEquals(1, gateway.requests.size());
        assertTrue(speaker.messages.isEmpty(), "no fixed planner-failure line is spoken");
        assertTrue(speaker.said.isEmpty(), "the model's silent reply is not spoken");
        assertTrue(speaker.errors.isEmpty());
    }

    @Test
    void toolSetShrinkAtApplyFallsBackToTheModel() {
        plannerMode(PlannerMode.ALWAYS);
        port.applyResult = ToolResult.error("access was revoked after the proposal");
        gateway.enqueue(text("I will plan it myself."));
        brain.post(said("build a house and bring iron"));
        String system = gateway.requests.get(0).system();
        assertTrue(system.contains("could not be started"), system);
        assertTrue(system.contains("Work out the next step yourself"), system);
    }

    private static ToolCall planRequest(String id, boolean showOnly) {
        JsonObject args = new JsonObject();
        if (showOnly) args.addProperty("show_only", true);
        return new ToolCall(id, "request_plan", args, args.toString(), null);
    }

    private static List<Message> toolMessages(FakeGateway.Request request) {
        return request.messages().stream().filter(m -> m.role() == Role.TOOL).toList();
    }

    @Test
    void theModelAsksForAPlanWithRequestPlan() {
        gateway.enqueue(calls("", planRequest("p1", false)));
        gateway.enqueue(text("Plan queued."));

        brain.post(said("do something complex"));

        assertEquals(1, port.proposed.size(), "request_plan asks the planner once");
        assertTrue(port.subjects.get(0) instanceof PlanSubject.OwnerOrder, "the model's request is the subject");
        assertEquals("do something complex", ((PlanSubject.OwnerOrder) port.subjects.get(0)).text());
        assertEquals(1, port.appliedFor.size(), "the drafted plan is applied through the existing planner port");
        assertEquals(2, gateway.requests.size(), "the model answers from the planner result");
        assertTrue(
                gateway.requests.get(1).system().contains("Steps are ready to run (plan #5 added"),
                gateway.requests.get(1).system());
        assertTrue(
                toolMessages(gateway.requests.get(1)).stream()
                        .anyMatch(m -> "p1".equals(m.toolCallId()) && m.text().contains("Steps are being prepared")),
                toolMessages(gateway.requests.get(1)).toString());
        assertEquals(List.of("Plan queued."), speaker.said);
    }

    @Test
    void requestPlanShowOnlyPresentsThePlanAndStartsNothing() {
        gateway.enqueue(calls("", planRequest("p1", true)));
        gateway.enqueue(text("Here is the plan to review."));

        brain.post(said("make a plan for a house"));

        assertEquals(1, port.proposed.size());
        assertTrue(port.appliedFor.isEmpty(), "show_only never queues the plan");
        assertEquals(2, gateway.requests.size());
        assertTrue(
                gateway.requests.get(1).system().contains("nothing has started"),
                gateway.requests.get(1).system());
        assertEquals(List.of("Here is the plan to review."), speaker.said);
    }

    @Test
    void aShowOnlyRequestRefusesEveryOtherCallInTheSameResponse() {
        gateway.enqueue(calls("", planRequest("p1", true), call("s1", "stay")));
        gateway.enqueue(text("Here is the plan."));

        brain.post(said("show me a plan first"));

        assertTrue(tools.executed.isEmpty(), "nothing may start while a proposal is pending: " + tools.executed);
        assertTrue(
                toolMessages(gateway.requests.get(1)).stream()
                        .anyMatch(m ->
                                "s1".equals(m.toolCallId()) && m.text().contains("Only request_plan with show_only")),
                toolMessages(gateway.requests.get(1)).toString());
    }

    @Test
    void requestPlanIsRefusedForAGuestAndWhenThePlannerIsOff() {
        UUID guest = UUID.fromString("00000000-0000-0000-0000-000000000002");
        gateway.enqueue(calls("", planRequest("p1", false)));
        gateway.enqueue(text("I cannot plan that."));
        brain.post(new BrainEvent.PlayerSaid(guest, "Bob", "plan something", BrainEvent.Source.CHAT));
        assertTrue(port.proposed.isEmpty(), "a guest cannot ask for a plan");
        assertTrue(
                toolMessages(gateway.requests.get(1)).stream()
                        .anyMatch(m -> m.text().contains("Only the owner can ask for a plan")),
                toolMessages(gateway.requests.get(1)).toString());

        plannerMode(PlannerMode.OFF);
        gateway.enqueue(calls("", planRequest("p2", false)));
        gateway.enqueue(text("The planner is off."));
        brain.post(said("plan something"));
        assertTrue(port.proposed.isEmpty(), "planner-off refuses the request without a provider call");
        assertTrue(
                toolMessages(gateway.requests.get(3)).stream()
                        .anyMatch(m -> m.text().contains("Automatic drafting is switched off")),
                toolMessages(gateway.requests.get(3)).toString());
    }

    @Test
    void aFailedPlanRequestFallsBackToTheModel() {
        port.answer = CompletableFuture.failedFuture(
                new PlannerException(new PlanFailure(PlanFailure.Code.REQUEST_FAILED, "TIMEOUT", 1)));
        gateway.enqueue(calls("", planRequest("p1", false)));
        gateway.enqueue(text("I will plan it step by step."));

        brain.post(said("build a house and bring iron"));

        assertEquals(1, port.proposed.size(), "the model chose to ask the planner");
        assertEquals(2, gateway.requests.size());
        String system = gateway.requests.get(1).system();
        assertTrue(system.contains("No steps were prepared (REQUEST_FAILED)"), system);
        assertTrue(system.contains("Work out the next step yourself"), system);
        assertEquals(List.of("I will plan it step by step."), speaker.said);
    }

    @Test
    void noPlannerPortMeansNoExtraStep() {
        brain.setPlannerPort(PlannerPort.NONE);
        gateway.enqueue(calls("", call("g1", "set_goal")));
        gateway.enqueue(text("Ok."));
        brain.post(said(BUILD_AND_BRING));
        assertEquals(2, gateway.requests.size());
        assertFalse(gateway.requests.get(1).system().contains("Internal instruction"));
    }

    @Test
    void aShortCorrectionKeepsTheOriginalOrderForThePlanner() {
        gateway.enqueue(calls("", planRequest("p1", false)));
        gateway.enqueue(text("Placing the chest."));
        brain.post(said("put a chest by the furnace without moving my logs"));
        assertEquals(1, port.proposed.size());
        assertEquals(
                "put a chest by the furnace without moving my logs",
                ((PlanSubject.OwnerOrder) port.subjects.get(0)).text());

        gateway.enqueue(calls("", planRequest("p2", false)));
        gateway.enqueue(text("Doubling it."));
        brain.post(said("make it double"));

        assertEquals(2, port.proposed.size(), "the correction asks the planner again");
        String merged = ((PlanSubject.OwnerOrder) port.subjects.get(1)).text();
        assertTrue(merged.contains("put a chest by the furnace without moving my logs"), merged);
        assertTrue(merged.contains("make it double"), merged);
        assertTrue(merged.contains("count 2"), merged);
        assertTrue(
                gateway.requests.get(2).messages().stream()
                        .anyMatch(m -> m.text().contains("[order correction context")),
                "the model receives the preserved order context: "
                        + gateway.requests.get(2).messages());
    }

    @Test
    void aCorrectionDoesNotPlanPastAPendingFurnaceQuestionAndKeepsTheAnswerContext() {
        gateway.enqueue(text("Which furnace should I use?"));
        brain.post(said("put a chest by the furnace"));
        assertTrue(speaker.said.contains("Which furnace should I use?"), speaker.said.toString());

        gateway.enqueue(calls("", planRequest("p1", false)));
        gateway.enqueue(text("Which furnace did you mean?"));
        brain.post(said("make it double"));

        assertTrue(port.proposed.isEmpty(), "no plan is queued while the furnace choice is unanswered");
        assertTrue(
                toolMessages(gateway.requests.get(2)).stream()
                        .anyMatch(m -> m.text().contains("clarification is still pending")),
                toolMessages(gateway.requests.get(2)).toString());

        gateway.enqueue(calls("", planRequest("p2", false)));
        gateway.enqueue(text("Planning the kitchen chest."));
        brain.post(said("the kitchen one"));

        assertEquals(1, port.proposed.size(), "the answer permits planning");
        String objective = ((PlanSubject.OwnerOrder) port.subjects.get(0)).text();
        assertTrue(objective.contains("put a chest by the furnace"), objective);
        assertTrue(objective.contains("make it double"), objective);
        assertTrue(objective.contains("count 2"), objective);
        assertTrue(objective.contains("the kitchen one"), objective);
    }

    @Test
    void aHeldAutomaticPlannerReturnsAnAcknowledgementWithinTheForegroundBudget() {
        plannerMode(PlannerMode.ALWAYS);
        port.answer = new CompletableFuture<>();
        gateway.enqueue(text("Working on the steps."));
        gateway.enqueue(text("Starting it."));

        brain.post(said("mine some iron"));
        assertEquals(0, gateway.requests.size(), "the automatic planner is held before the model");
        scheduler.advance(CompanionBrain.FOREGROUND_PLANNER_BUDGET_MILLIS - 1);
        assertEquals(0, gateway.requests.size(), "within the budget the planner still holds the turn");

        scheduler.advance(1);
        assertEquals(1, gateway.requests.size(), "a held planner hands the turn to the model for an acknowledgement");
        assertEquals(List.of("Working on the steps."), speaker.said);
        assertTrue(port.appliedFor.isEmpty(), "nothing has started before the proposal arrives");

        port.answer.complete(proposal());
        assertEquals(1, port.appliedFor.size(), "the late proposal still applies through the planner port");
        assertEquals(List.of("Working on the steps.", "Starting it."), speaker.said);
        assertEquals(2, gateway.requests.size(), "the late proposal opens one follow-up turn");
    }

    @Test
    void anUnrelatedBackgroundFailureDoesNotDiscardAHeldDetachedProposal() {
        port.answer = new CompletableFuture<>();
        gateway.enqueue(calls("Let me work that out.", planRequest("p1", false)));
        gateway.enqueue(text("Noted."));
        gateway.enqueue(text("Starting on it."));
        gateway.enqueue(text("Noted."));

        brain.post(said("do something complex"));
        assertEquals(List.of("Let me work that out."), speaker.said);
        brain.post(new BrainEvent.TaskFinished(7, 99L, 0L, "mine_tools", false, "unrelated branch failed", ""));
        port.answer.complete(proposal());

        assertEquals(1, port.appliedFor.size(), "an unrelated failure must not discard the accepted order");
    }

    @Test
    void aRelevantFailureStillInvalidatesAHeldDetachedProposalAndReachesTheModel() {
        port.answer = new CompletableFuture<>();
        gateway.enqueue(calls("Let me work that out.", planRequest("p1", false)));
        gateway.enqueue(text("Noted."));
        gateway.enqueue(text("That work failed, so I will check the queue."));
        gateway.enqueue(text("Noted."));

        brain.post(said("do something complex"));
        brain.post(new BrainEvent.TaskFinished(7, 0L, 0L, "go_to", false, "no safe route", ""));
        port.answer.complete(proposal());

        assertTrue(port.appliedFor.isEmpty(), "a relevant owner-order failure invalidates the stale proposal");
        assertTrue(
                speaker.said.contains("That work failed, so I will check the queue."),
                "the relevant blocker reaches the model through the follow-up: " + speaker.said);
        assertTrue(
                gateway.requests.stream()
                        .flatMap(request -> request.messages().stream())
                        .anyMatch(message -> message.text() != null
                                && message.text().contains("relevant task failed")
                                && message.text().contains("go_to")),
                "the follow-up carries the relevant failure detail");
    }
}
