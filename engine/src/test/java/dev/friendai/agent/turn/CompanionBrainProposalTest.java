package dev.friendai.agent.turn;

import static dev.friendai.testutil.FakeGateway.calls;
import static dev.friendai.testutil.FakeGateway.text;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.friendai.agent.goal.Goal;
import dev.friendai.agent.goal.GoalStatus;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.plan.PlanProposal;
import dev.friendai.agent.plan.PlanSubject;
import dev.friendai.agent.plan.PlannerInput;
import dev.friendai.execution.queue.GuardAction;
import dev.friendai.execution.queue.PlanDefinition;
import dev.friendai.execution.queue.PlanNode;
import dev.friendai.execution.queue.QueuedStep;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.testutil.FakeGateway;
import dev.friendai.testutil.FakeToolExecutor;
import dev.friendai.testutil.ManualScheduler;
import dev.friendai.testutil.RecordingSpeaker;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The model chooses to show a plan before any work starts by calling request_plan with show_only. The planner's
 * proposal is validated and presented, never queued; the turn may only look. The plan starts when the owner
 * approves it, and a changed request drops it.
 */
class CompanionBrainProposalTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final String PROPOSE_ONLY = "Make a plan to build a house. Do nothing yet.";
    /** An exact approval that also names planning work, so the turn must not plan the order a second time. */
    private static final String APPROVE = "выполняй план";

    /** Answers with a fixed proposal and records every call the brain makes. */
    private static final class FakePort implements PlannerPort {
        final List<PlanSubject> proposed = new ArrayList<>();
        final List<PlanSubject> applied = new ArrayList<>();
        final List<PlanSubject> validated = new ArrayList<>();
        ToolResult validateResult = ToolResult.ok("Valid plan (worst-case actions: 1)");
        ToolResult applyResult = ToolResult.ok("plan #9 added: 1 jobs");
        CompletableFuture<PlanProposal> answer = CompletableFuture.completedFuture(proposal());

        @Override
        public Optional<PlannerInput> inputFor(PlanSubject subject, Caller caller, String failure) {
            Goal goal = new Goal(1, "house", List.of(), GoalStatus.ACTIVE, 0, 0, List.of(), 0, false);
            return Optional.of(PlannerInput.promptOnly(goal, "w", "t", "", Optional.empty(), List.of(), failure));
        }

        @Override
        public CompletableFuture<PlanProposal> propose(PlannerInput input) {
            proposed.add(
                    input.targetPlanId() > 0
                            ? null
                            : new PlanSubject.OwnerOrder(input.goal().text()));
            return answer;
        }

        @Override
        public ToolResult validate(Caller caller, PlanSubject subject, PlanProposal proposal) {
            validated.add(subject);
            return validateResult;
        }

        @Override
        public ToolResult apply(Caller caller, PlanSubject subject, PlanProposal proposal) {
            applied.add(subject);
            return applyResult;
        }
    }

    private static PlanProposal proposal() {
        PlanDefinition plan = new PlanDefinition(List.of(new PlanNode.Action(new QueuedStep(
                "mine_blocks", new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of()))));
        return new PlanProposal(plan, new JsonArray(), "gather first, then build", "a finished house");
    }

    private static ToolCall planRequest(String id, boolean showOnly) {
        JsonObject args = new JsonObject();
        if (showOnly) args.addProperty("show_only", true);
        return new ToolCall(id, "request_plan", args, args.toString(), null);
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
                .offers("queue_add", "set_goal", "mine_blocks", "stay", "remember", "request_plan");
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

    private Caller owner() {
        return new Caller(OWNER, "Owner", AccessLevel.OWNER);
    }

    /** The model asks to see a plan first; the second response is what it says after the proposal is presented. */
    private void showProposal(String reply) {
        gateway.enqueue(calls("", planRequest("p1", true)));
        gateway.enqueue(text(reply));
        brain.post(said(PROPOSE_ONLY));
    }

    @Test
    void aProposalIsShownAndNothingIsQueued() {
        showProposal("Here is the plan: 1) mine stone.");

        assertEquals(1, port.validated.size(), "the plan is checked before it is shown");
        assertTrue(port.applied.isEmpty(), "a plan the owner has not approved must not be queued");
        assertEquals(2, gateway.requests.size(), "the model is asked once more after the planner answered");
        String system = gateway.requests.get(1).system();
        assertTrue(system.contains("nothing has started"), system);
        assertTrue(system.contains("Do not start or add anything"), system);
        assertEquals(List.of("Here is the plan: 1) mine stone."), speaker.said);
    }

    @Test
    void theProposalTurnOffersOnlyReadOnlyTools() {
        gateway.enqueue(calls("", planRequest("p1", true)));
        gateway.enqueue(calls("Planning.", FakeGateway.call("q1", "queue_add"), FakeGateway.call("s1", "set_goal")));
        gateway.enqueue(text("I will only describe it."));

        brain.post(said(PROPOSE_ONLY));

        List<ToolSpec> offered = gateway.requests.get(1).tools();
        assertTrue(offered.stream().noneMatch(spec -> spec.name().equals("queue_add")), "no queueing");
        assertTrue(offered.stream().noneMatch(spec -> spec.name().equals("set_goal")), "no goal change");
        assertTrue(
                offered.stream().allMatch(spec -> readOnly(spec.name())),
                "only observation: " + offered.stream().map(ToolSpec::name).toList());
    }

    @Test
    void aModelThatTriesToQueueAnywayIsRefusedWithoutEffect() {
        gateway.enqueue(calls("", planRequest("p1", true)));
        gateway.enqueue(calls("", FakeGateway.call("q1", "queue_add")));
        gateway.enqueue(text("I will only describe it."));

        brain.post(said(PROPOSE_ONLY));

        assertTrue(tools.executed.isEmpty(), "no tool may run on a proposal turn, not even a refused one");
        assertEquals(3, gateway.requests.size(), "the refusal reaches the model as an ordinary tool result");
        assertEquals(
                1,
                gateway.requests.get(2).messages().stream()
                        .filter(message -> message.text().contains("not offered"))
                        .count());
        assertTrue(port.applied.isEmpty());
    }

    @Test
    void anApprovedPlanIsQueuedOnceAndNotReplaced() {
        showProposal("Here is the plan.");
        long id = brain.pendingPlanId(OWNER).orElseThrow();

        String note = brain.approvePendingPlan(owner(), id);

        assertEquals(1, port.applied.size(), "the approved plan is queued exactly once");
        assertTrue(port.applied.get(0) instanceof PlanSubject.OwnerOrder);
        assertTrue(note.contains("The owner approved what you proposed"), note);
        assertTrue(brain.pendingPlanId(OWNER).isEmpty(), "the approval consumes the pending proposal");
        assertTrue(
                brain.approvePendingPlan(owner(), id).contains("no plan proposal"), "a replayed approval is refused");
        assertEquals(1, port.applied.size(), "a replay never queues again");
    }

    private static PlanProposal chestProposal(int chestX) {
        JsonObject args = new JsonObject();
        args.addProperty("item", "minecraft:oak_planks");
        args.addProperty("count", 4);
        args.addProperty("x", chestX);
        args.addProperty("y", 64);
        args.addProperty("z", 0);
        PlanDefinition plan = new PlanDefinition(List.of(new PlanNode.Action(
                new QueuedStep("take_items", args, null, List.of(), GuardAction.WAIT, null, 1, List.of()))));
        return new PlanProposal(plan, new JsonArray(), "", "");
    }

    @Test
    void aNewProposalReplacesThePreviewAndInvalidatesTheOldApproval() {
        port.answer = CompletableFuture.completedFuture(chestProposal(2));
        showProposal("First plan.");
        long first = brain.pendingPlanId(OWNER).orElseThrow();
        assertTrue(
                gateway.requests.get(1).system().contains("source chest at 2 64 0"),
                "the preview is generated from the validated typed proposal");

        port.answer = CompletableFuture.completedFuture(chestProposal(9));
        gateway.enqueue(calls("", planRequest("p2", true)));
        gateway.enqueue(text("Second plan."));
        brain.post(said("No, use the other chest instead."));

        long second = brain.pendingPlanId(OWNER).orElseThrow();
        assertTrue(first != second, "a revised proposal gets a new identity");
        String revised = gateway.requests.get(3).system();
        assertTrue(revised.contains("source chest at 9 64 0"), "the revised preview names the new chest: " + revised);
        assertFalse(revised.contains("source chest at 2 64 0"), "the old chest is no longer in the preview");
        assertTrue(
                brain.approvePendingPlan(owner(), first).contains("no plan proposal"),
                "the old approval cannot start the revised proposal");
        assertEquals(0, port.applied.size());
        assertTrue(brain.approvePendingPlan(owner(), second).contains("The owner approved"));
        assertEquals(1, port.applied.size(), "the current proposal is approved once");
    }

    @Test
    void thePendingPlanCardShowsValidatedStepsAndRejectsOnlyItsExactIdentity() {
        port.answer = CompletableFuture.completedFuture(chestProposal(2));
        showProposal("Here is the plan.");
        long id = brain.pendingPlanId(OWNER).orElseThrow();
        var view = brain.pendingPlanView(OWNER).orElseThrow();
        assertEquals(id, view.id());
        assertTrue(view.goal().contains(PROPOSE_ONLY), view.goal());
        assertTrue(
                view.steps().stream()
                        .anyMatch(line -> line.contains("take_items minecraft:oak_planks x4")
                                && line.contains("source chest at 2 64 0")),
                "the card shows the actual validated step: " + view.steps());

        var guest = new Caller(UUID.randomUUID(), "Guest", AccessLevel.GUEST);
        assertFalse(brain.rejectPendingPlanOutcome(guest, id).rejected(), "only the owner can reject");
        assertFalse(brain.approvePendingPlanOutcome(guest, id).started(), "only the owner can approve");
        assertTrue(brain.pendingPlanView(OWNER).isPresent(), "unauthorized attempts leave the proposal");

        var rejected = brain.rejectPendingPlanOutcome(owner(), id);
        assertTrue(rejected.rejected(), rejected.note());
        assertTrue(port.applied.isEmpty(), "rejection starts nothing");
        assertTrue(brain.pendingPlanView(OWNER).isEmpty(), "the rejected card is gone");
        assertFalse(brain.rejectPendingPlanOutcome(owner(), id).rejected(), "a replayed rejection is refused");
        assertFalse(brain.approvePendingPlanOutcome(owner(), id).started(), "a rejected id cannot be approved later");
    }

    @Test
    void anExpiredOrReplacedCardIsNoLongerShownOrApprovable() {
        showProposal("First plan.");
        long first = brain.pendingPlanId(OWNER).orElseThrow();
        assertTrue(brain.pendingPlanView(OWNER).isPresent());
        port.answer = CompletableFuture.completedFuture(chestProposal(9));
        gateway.enqueue(calls("", planRequest("p2", true)));
        gateway.enqueue(text("Second plan."));
        brain.post(said("No, use the other chest instead."));
        long second = brain.pendingPlanId(OWNER).orElseThrow();
        assertEquals(second, brain.pendingPlanView(OWNER).orElseThrow().id());
        assertTrue(brain.pendingPlanView(OWNER).orElseThrow().steps().stream()
                .anyMatch(line -> line.contains("source chest at 9 64 0")));
        assertFalse(brain.approvePendingPlanOutcome(owner(), first).started(), "the replaced card cannot act");
        scheduler.advance(CompanionBrain.PROPOSAL_TTL_MILLIS + 1);
        assertTrue(brain.pendingPlanView(OWNER).isEmpty(), "an expired card is no longer shown");
        assertFalse(brain.approvePendingPlanOutcome(owner(), second).started(), "an expired card cannot start");
        assertFalse(brain.rejectPendingPlanOutcome(owner(), second).rejected(), "an expired card cannot be rejected");
    }

    @Test
    void textAloneCannotApproveTheProposal() {
        showProposal("Here is the plan.");
        long id = brain.pendingPlanId(OWNER).orElseThrow();
        gateway.enqueue(text("Okay."));

        brain.post(said(APPROVE));

        assertTrue(port.applied.isEmpty(), "words in chat never approve a pending plan");
        assertTrue(brain.pendingPlanId(OWNER).isEmpty(), "the chat moved on and dropped the proposal");
        assertTrue(
                brain.approvePendingPlan(owner(), id).contains("no plan proposal"),
                "the stale proposal id cannot be replayed");
    }

    @Test
    void quotedOrHypotheticalWordsNeverApprove() {
        showProposal("Here is the plan.");
        long id = brain.pendingPlanId(OWNER).orElseThrow();
        gateway.enqueue(text("Okay."));

        brain.post(said("I only said \"go ahead\" as an example; do not start."));

        assertTrue(port.applied.isEmpty(), "a quoted or hypothetical sentence is not an owner action");
        assertTrue(brain.approvePendingPlan(owner(), id).contains("no plan proposal"));
    }

    @Test
    void anotherOwnerAndAnExpiredProposalCannotApprove() {
        showProposal("Here is the plan.");
        long id = brain.pendingPlanId(OWNER).orElseThrow();

        UUID other = UUID.fromString("00000000-0000-0000-0000-000000000002");
        assertTrue(
                brain.approvePendingPlan(new Caller(other, "Other", AccessLevel.OWNER), id)
                        .contains("no plan proposal"),
                "another owner's action cannot approve this proposal");
        assertTrue(port.applied.isEmpty());

        scheduler.advance(CompanionBrain.PROPOSAL_TTL_MILLIS + 1);
        assertTrue(brain.approvePendingPlan(owner(), id).contains("expired"), "an expired proposal is refused");
        assertTrue(port.applied.isEmpty());
    }

    @Test
    void aChangedRequestDropsTheProposalInsteadOfApprovingIt() {
        showProposal("Here is the plan.");

        gateway.enqueue(text("Understood."));
        brain.post(said("build a house and bring iron"));

        assertTrue(port.applied.isEmpty(), "the changed request drops the shown proposal unapplied");
        assertEquals(1, port.validated.size(), "the dropped proposal is not validated again");
        assertFalse(
                gateway.requests.get(2).system().contains("The owner approved what you proposed"),
                "the dropped proposal is never queued");
        assertEquals(1, port.proposed.size(), "the model chose not to ask for a second plan");
    }

    @Test
    void aFailedValidationShowsNoPlanAndSaysWhy() {
        port.validateResult = ToolResult.error("Invalid plan:\n- mine_blocks needs a count");
        showProposal("I could not shape it.");

        assertTrue(port.applied.isEmpty());
        String system = gateway.requests.get(1).system();
        assertTrue(system.contains("did not pass validation"), system);
        assertTrue(system.contains("mine_blocks needs a count"), system);
    }

    @Test
    void anApprovalOutcomeTellsTheCommandWhetherWorkStarted() {
        showProposal("Here is the plan.");
        long refusedId = brain.pendingPlanId(OWNER).orElseThrow();
        port.applyResult = ToolResult.error("Invalid plan: with the companion's current state every condition skips");

        CompanionBrain.ApprovalOutcome refused = brain.approvePendingPlanOutcome(owner(), refusedId);

        assertFalse(refused.started(), "a refused apply is never reported as started");
        assertTrue(refused.note().contains("could not start"), refused.note());

        showProposal("Here is the plan.");
        long startedId = brain.pendingPlanId(OWNER).orElseThrow();
        port.applyResult = ToolResult.ok("plan #9 added: 1 jobs");
        CompanionBrain.ApprovalOutcome started = brain.approvePendingPlanOutcome(owner(), startedId);

        assertTrue(started.started(), started.note());
    }

    @Test
    void aPlanTheQueueRefusesAtApprovalIsReportedNotStarted() {
        showProposal("Here is the plan.");
        long id = brain.pendingPlanId(OWNER).orElseThrow();
        port.applyResult = ToolResult.error("Invalid plan: with the companion's current state every condition skips");

        String note = brain.approvePendingPlan(owner(), id);

        assertTrue(note.contains("could not start"), note);
        assertTrue(note.contains("every condition skips"), note);
        assertTrue(brain.pendingPlanId(OWNER).isEmpty(), "a refused proposal is consumed instead of replayed");
    }

    @Test
    void aStopWhileWaitingForTheOwnerForgetsTheProposal() {
        showProposal("Here is the plan.");
        long id = brain.pendingPlanId(OWNER).orElseThrow();

        brain.cancel();

        assertTrue(port.applied.isEmpty(), "a cancelled turn leaves no plan to approve");
        assertTrue(brain.pendingPlanId(OWNER).isEmpty(), "a stop drops the waiting proposal");
        assertTrue(
                brain.approvePendingPlan(owner(), id).contains("no plan proposal"),
                "a cancelled proposal cannot be approved later");
    }

    @Test
    void aPlanRequestWithoutShowOnlyQueuesThroughTheSamePort() {
        gateway.enqueue(calls("", planRequest("p1", false)));
        gateway.enqueue(text("Working on it."));

        brain.post(said("build a house and bring iron"));

        assertEquals(1, port.proposed.size(), "the model asked for a plan");
        assertEquals(1, port.applied.size(), "an ordinary plan request queues its plan");
        assertTrue(port.validated.isEmpty(), "no separate validation for a queued plan");
        assertEquals(2, gateway.requests.size(), "the turn answers after the queued result");
        assertNotNull(speaker.said);
        assertFalse(speaker.said.isEmpty());
    }

    /** The groups a proposal turn may offer: observation, never work. */
    private static boolean readOnly(String tool) {
        return switch (tool) {
            case "stay", "mine_blocks", "queue_add", "set_goal", "request_plan" -> false;
            default -> true;
        };
    }

    private static BrainEvent said(String text) {
        return new BrainEvent.PlayerSaid(OWNER, "Steve", text, BrainEvent.Source.CHAT);
    }
}
