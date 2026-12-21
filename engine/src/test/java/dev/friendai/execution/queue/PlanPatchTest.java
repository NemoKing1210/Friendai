package dev.friendai.execution.queue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.util.List;
import org.junit.jupiter.api.Test;

class PlanPatchTest {
    private static QueuedStep step(String tool) {
        return new QueuedStep(tool, new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of());
    }

    private static PlanNode action(String tool) {
        return new PlanNode.Action(step(tool));
    }

    @Test
    void aRootRangeIsReplacedInPlace() {
        PlanDefinition plan = new PlanDefinition(List.of(action("a"), action("b"), action("c")));
        PlanDefinition patched = PlanPatch.replace(plan, List.of(), 1, 1, List.of(action("x"), action("y")));
        assertEquals(
                List.of("a", "x", "y", "c"),
                patched.nodes().stream()
                        .map(node -> ((PlanNode.Action) node).step().tool())
                        .toList());
    }

    @Test
    void aConditionalBranchIsPatched() {
        PlanDefinition plan = new PlanDefinition(
                List.of(new PlanNode.Conditional(new Guard.OwnerOnline(), List.of(action("a")), List.of(action("b")))));
        PlanDefinition patched = PlanPatch.replace(plan, List.of(0, 1), 0, 1, List.of(action("x")));
        var conditional = (PlanNode.Conditional) patched.nodes().getFirst();
        assertEquals(
                "x",
                ((PlanNode.Action) conditional.thenNodes().getFirst()).step().tool());
        assertEquals(
                "b",
                ((PlanNode.Action) conditional.elseNodes().getFirst()).step().tool());
    }

    @Test
    void anUnstartedStructuredPlanIsPatchedBehindItsFingerprint() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        PlanDefinition plan = new PlanDefinition(
                List.of(new PlanNode.Conditional(new Guard.OwnerOnline(), List.of(action("a")), List.of(action("b")))));
        long id = queue.addStructuredPlan("p", plan, PlanOptions.DEFAULT);
        String fingerprint = PlanFingerprint.of(queue, id);
        var result = PlanPatch.apply(queue, id, fingerprint, List.of(0, 1), 0, 1, List.of(action("x")));
        assertEquals(true, result.ok(), result.text());
        var conditional = (PlanNode.Conditional)
                queue.plan(id).orElseThrow().definition().nodes().getFirst();
        assertEquals(
                "x",
                ((PlanNode.Action) conditional.thenNodes().getFirst()).step().tool());
        assertEquals(false, fingerprint.equals(PlanFingerprint.of(queue, id)));
    }

    @Test
    void aStartedStructuredPlanCannotBeRewritten() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        PlanDefinition plan = new PlanDefinition(List.of(action("a")));
        long id = queue.addStructuredPlan("p", plan, PlanOptions.DEFAULT);
        queue.addJob(id, step("wait"));
        assertEquals(
                false,
                PlanPatch.apply(queue, id, "", List.of(), 0, 1, List.of(action("x")))
                        .ok());
    }

    @Test
    void aRepeatBodyIsPatched() {
        PlanDefinition plan =
                new PlanDefinition(List.of(new PlanNode.Repeat(List.of(action("a")), new Guard.OwnerOnline(), 2)));
        PlanDefinition patched = PlanPatch.replace(plan, List.of(0, 3), 0, 1, List.of(action("x")));
        var repeat = (PlanNode.Repeat) patched.nodes().getFirst();
        assertEquals("x", ((PlanNode.Action) repeat.body().getFirst()).step().tool());
        assertEquals(2, repeat.maxIterations());
    }

    /** Facts whose owner presence is known, so an owner_online condition settles and advances the cursor. */
    private static final GuardFacts OWNER_ONLINE = new GuardFacts() {
        @Override
        public int countItems(String idOrTag) {
            return 0;
        }

        @Override
        public int emptySlots() {
            return 36;
        }

        @Override
        public float healthFraction() {
            return 1f;
        }

        @Override
        public int ownerDistance() {
            return 0;
        }

        @Override
        public int countBlocks(String idOrTag, int radius) {
            return 0;
        }

        @Override
        public String dimension() {
            return "minecraft:overworld";
        }

        @Override
        public Boolean ownerOnline() {
            return true;
        }
    };

    @Test
    void aSatisfiedConditionThatAdvancedTheCursorIsPatchedWithoutCrashing() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        // A condition the world settles before any job is emitted advances nextIndex while the cursor has no jobs.
        PlanDefinition plan = new PlanDefinition(
                List.of(new PlanNode.Conditional(new Guard.OwnerOnline(), List.of(action("a")), List.of(action("b")))));
        long id = queue.addStructuredPlan("p", plan, PlanOptions.DEFAULT);
        var transition = PlanInterpreter.advance(
                plan, PlanCursor.start(0, 0), OWNER_ONLINE, new PlanInterpreter.ActionResult.None());
        assertTrue(
                transition.event() instanceof PlanInterpreter.Event.EmitAction,
                "the first advance selects a branch and emits its action: " + transition.event());
        PlanCursor advanced = transition.cursor();
        assertTrue(advanced.stack().getFirst().nextIndex() > 0, "the cursor advanced behind the patch");
        queue.updatePlanCursor(id, advanced);
        assertEquals(0, queue.jobsOfPlan(id).size(), "no job was emitted, so the plan is still unstarted");

        var result = PlanPatch.apply(queue, id, PlanFingerprint.of(queue, id), List.of(), 0, 1, List.of(action("x")));

        assertTrue(result.ok(), result.text());
        PlanRecord patched = queue.plan(id).orElseThrow();
        // The next advance on the patched tree must emit the expected action, never throw on an invalid route.
        var next = PlanInterpreter.advance(
                patched.definition(), patched.cursor(), OWNER_ONLINE, new PlanInterpreter.ActionResult.None());
        assertTrue(
                next.event() instanceof PlanInterpreter.Event.EmitAction emitted
                        && emitted.step().tool().equals("x"),
                "the patched tree advances cleanly: " + next.event());
    }

    @Test
    void aNestedPatchBehindAnAdvancedCursorIsRefused() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        PlanDefinition plan = new PlanDefinition(
                List.of(new PlanNode.Conditional(new Guard.OwnerOnline(), List.of(action("a")), List.of(action("b")))));
        long id = queue.addStructuredPlan("p", plan, PlanOptions.DEFAULT);
        PlanCursor advanced = PlanInterpreter.advance(
                        plan, PlanCursor.start(0, 0), OWNER_ONLINE, new PlanInterpreter.ActionResult.None())
                .cursor();
        queue.updatePlanCursor(id, advanced);

        var result =
                PlanPatch.apply(queue, id, PlanFingerprint.of(queue, id), List.of(0, 2), 0, 1, List.of(action("x")));
        assertFalse(result.ok(), "a nested edit behind an advanced cursor is refused, not applied: " + result.text());
        assertTrue(result.text().contains("advanced"), result.text());
    }
}
