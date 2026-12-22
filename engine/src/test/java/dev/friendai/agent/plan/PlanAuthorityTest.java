package dev.friendai.agent.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.friendai.execution.queue.FailurePolicy;
import dev.friendai.execution.queue.GuardAction;
import dev.friendai.execution.queue.Job;
import dev.friendai.execution.queue.JobState;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PlanAuthorityTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID GUEST = UUID.fromString("00000000-0000-0000-0000-000000000002");

    private static Job job(long id, String tool, JobState state, UUID principal) {
        return new Job(
                id,
                7,
                tool,
                new JsonObject(),
                0,
                false,
                id,
                state,
                List.of(),
                GuardAction.WAIT,
                FailurePolicy.ASK,
                1,
                0,
                List.of(),
                "",
                0,
                principal);
    }

    @Test
    void theFailedJobsPrincipalOwnsThePlan() {
        List<Job> jobs = List.of(
                job(1, "mine_blocks", JobState.DONE, OWNER),
                job(2, "mine_blocks", JobState.FAILED, GUEST),
                job(3, "go_to", JobState.PENDING, OWNER));
        assertEquals(GUEST, PlanAuthority.principal(jobs, OWNER));
    }

    @Test
    void aTroubledPlanIsConsultedAsItsOwnPrincipal() {
        List<Job> jobs = List.of(job(1, "build_structure", JobState.FAILED, GUEST));
        assertEquals(
                GUEST,
                PlanAuthority.consultAs(new PlanSubject.TroubledPlan(3, ""), jobs, OWNER, OWNER),
                "a guest's failed plan is replanned with the guest's access, never the owner's");
    }

    @Test
    void anOwnerOrderIsConsultedAsTheTurnsCaller() {
        assertEquals(GUEST, PlanAuthority.consultAs(new PlanSubject.OwnerOrder("build"), List.of(), OWNER, GUEST));
    }

    @Test
    void aPlanWithNoJobsBelongsToTheOwner() {
        assertEquals(OWNER, PlanAuthority.principal(List.of(), OWNER));
    }

    private static dev.friendai.execution.queue.QueuedStep step(String tool, UUID principal) {
        return new dev.friendai.execution.queue.QueuedStep(
                tool,
                new JsonObject(),
                null,
                List.of(),
                GuardAction.WAIT,
                FailurePolicy.ASK,
                1,
                List.of(),
                principal,
                true);
    }

    @Test
    void aZeroJobPlanRunsAsThePrincipalOnItsOwnActions() {
        var guestTree = new dev.friendai.execution.queue.PlanDefinition(
                List.of(new dev.friendai.execution.queue.PlanNode.Action(step("mine_blocks", GUEST))));
        assertEquals(java.util.Optional.of(GUEST), PlanAuthority.soleActionPrincipal(guestTree));

        var ownerTree = new dev.friendai.execution.queue.PlanDefinition(
                List.of(new dev.friendai.execution.queue.PlanNode.Action(step("mine_blocks", OWNER))));
        assertEquals(
                java.util.Optional.of(OWNER),
                PlanAuthority.soleActionPrincipal(ownerTree),
                "a zero-job plan must not silently run as the owner when its actions name a guest");

        var mixed = new dev.friendai.execution.queue.PlanDefinition(List.of(
                new dev.friendai.execution.queue.PlanNode.Action(step("mine_blocks", GUEST)),
                new dev.friendai.execution.queue.PlanNode.Action(step("go_to", OWNER))));
        assertTrue(
                PlanAuthority.soleActionPrincipal(mixed).isEmpty(),
                "a tree that mixes principals cannot be attributed to one actor");

        var unbound = new dev.friendai.execution.queue.PlanDefinition(
                List.of(new dev.friendai.execution.queue.PlanNode.Action(step("mine_blocks", null))));
        assertTrue(
                PlanAuthority.soleActionPrincipal(unbound).isEmpty(),
                "a tree with no stored principal proves nothing about who may run it");
    }

    @Test
    void anOwnerHoldsAPlanOfTrustedWork() {
        List<Job> jobs = List.of(job(1, "mine_blocks", JobState.PENDING, OWNER));
        assertTrue(PlanAuthority.holds(
                jobs,
                new Caller(OWNER, "Steve", AccessLevel.OWNER),
                tool -> Map.of("mine_blocks", AccessLevel.TRUSTED).get(tool)));
    }

    @Test
    void aGuestDoesNotHoldAPlanThatNeedsTrustedWork() {
        List<Job> jobs = List.of(job(1, "mine_blocks", JobState.PENDING, GUEST));
        assertFalse(PlanAuthority.holds(
                jobs,
                new Caller(GUEST, "Bob", AccessLevel.GUEST),
                tool -> Map.of("mine_blocks", AccessLevel.TRUSTED).get(tool)));
    }

    @Test
    void aStepWhoseAccessCannotBeCheckedIsNotHeld() {
        List<Job> jobs = List.of(job(1, "no_such_tool", JobState.PENDING, OWNER));
        assertFalse(PlanAuthority.holds(jobs, new Caller(OWNER, "Steve", AccessLevel.OWNER), tool -> null));
    }

    @Test
    void anUnstartedTreeIsCheckedAgainstTheCallerNotTreatedAsEmpty() {
        var definition = new dev.friendai.execution.queue.PlanDefinition(java.util.List.of(
                new dev.friendai.execution.queue.PlanNode.Action(new dev.friendai.execution.queue.QueuedStep(
                        "build_structure",
                        new JsonObject(),
                        null,
                        List.of(),
                        GuardAction.WAIT,
                        FailurePolicy.ASK,
                        1,
                        List.of()))));
        var required = (java.util.function.Function<String, AccessLevel>)
                tool -> Map.of("build_structure", AccessLevel.OWNER).get(tool);
        assertTrue(
                PlanAuthority.holdsTree(definition, new Caller(GUEST, "Guest", AccessLevel.TRUSTED), required) == false,
                "a guest cannot hold a tree whose step needs owner access");
        assertTrue(
                PlanAuthority.holdsTree(definition, new Caller(OWNER, "Owner", AccessLevel.OWNER), required),
                "the owner holds it");
    }

    @Test
    void anUnstartedTreeWithAnUnknownToolIsNotHeld() {
        var definition = new dev.friendai.execution.queue.PlanDefinition(java.util.List.of(
                new dev.friendai.execution.queue.PlanNode.Action(new dev.friendai.execution.queue.QueuedStep(
                        "unknown_tool",
                        new JsonObject(),
                        null,
                        List.of(),
                        GuardAction.WAIT,
                        FailurePolicy.ASK,
                        1,
                        List.of()))));
        assertTrue(
                !PlanAuthority.holdsTree(definition, new Caller(OWNER, "Owner", AccessLevel.OWNER), tool -> null),
                "a tree naming an unknown tool is not held, so a stale repair cannot install it");
    }
}
