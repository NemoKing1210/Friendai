package dev.friendai.execution.queue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.List;
import org.junit.jupiter.api.Test;

class PlanPatchPolicyTest {
    private static QueuedStep step() {
        return new QueuedStep("wait", new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of());
    }

    private static QueuedStep step(String tool) {
        return new QueuedStep(tool, new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of());
    }

    private static GuardFacts facts() {
        return new GuardFacts() {
            @Override
            public int countItems(String idOrTag) {
                return 0;
            }

            @Override
            public int emptySlots() {
                return 0;
            }

            @Override
            public float healthFraction() {
                return 1;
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
        };
    }

    @Test
    void aFlatPendingStepIsPatchable() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        long plan = queue.addPlan("p", List.of(step()), PlanOptions.DEFAULT).planId();
        long job = queue.jobsOfPlan(plan).getFirst().id();
        assertTrue(PlanPatchPolicy.reject(queue, job).isEmpty());
    }

    @Test
    void aFlatDoneStepIsRejected() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        long plan = queue.addPlan("p", List.of(step()), PlanOptions.DEFAULT).planId();
        long job = queue.jobsOfPlan(plan).getFirst().id();
        queue.finish(job, "done");
        String refusal = PlanPatchPolicy.reject(queue, job).orElseThrow();
        assertTrue(refusal.contains("already finished (done)"), refusal);
        assertTrue(refusal.contains("nothing to replace"), refusal);
    }

    @Test
    void aFlatFailedStepIsPatchable() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        long plan = queue.addPlan("p", List.of(step()), PlanOptions.DEFAULT).planId();
        long job = queue.jobsOfPlan(plan).getFirst().id();
        queue.fail(job, "no route");
        assertTrue(PlanPatchPolicy.reject(queue, job).isEmpty());
        var replaced = queue.replace(job, List.of(step()));
        assertTrue(replaced.ok(), replaced.text());
        assertTrue(queue.plans().stream().anyMatch(p -> p.id() == plan), "the plan must stay active");
        assertTrue(
                queue.jobsOfPlan(plan).stream().anyMatch(j -> j.state() == JobState.PENDING),
                "the replacement must be pending");
    }

    @Test
    void aStartedStructuredFlatPlanRepairsItsFailedActionAndKeepsTheRest() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        PlanDefinition definition =
                new PlanDefinition(List.of(new PlanNode.Action(step("craft_item")), new PlanNode.Action(step("jump"))));
        long plan = queue.addStructuredPlan("p", definition, PlanOptions.DEFAULT);
        PlanInterpreter.Transition emitted = PlanInterpreter.advance(
                definition, queue.plan(plan).orElseThrow().cursor(), facts(), new PlanInterpreter.ActionResult.None());
        PlanInterpreter.Event.EmitAction emit =
                assertInstanceOf(PlanInterpreter.Event.EmitAction.class, emitted.event());
        queue.updatePlanCursor(plan, emitted.cursor());
        Job failed = queue.addJob(plan, emit.step());
        queue.updatePlanCursor(plan, queue.plan(plan).orElseThrow().cursor().withPendingJob(failed.id()));
        queue.fail(failed.id(), "no route");

        assertTrue(PlanPatchPolicy.replaceableStartedAction(
                queue.plan(plan).orElseThrow(), queue.job(failed.id()).orElseThrow()));
        assertTrue(
                PlanPatchPolicy.reject(queue, failed.id()).isEmpty(),
                "the failed current action of a started flat plan is repairable");
        assertTrue(
                PlanPatchPolicy.repairTarget(queue, plan)
                        .map(target -> target.id() == failed.id())
                        .orElse(false),
                "a repair targets the failed step");
        assertTrue(PlanPatchPolicy.rejectPlan(queue, plan).isEmpty(), "its preflight agrees");

        var replaced = queue.replace(failed.id(), List.of(step("go_to"), step("go_to")));
        assertTrue(replaced.ok(), replaced.text());
        assertTrue(queue.job(failed.id()).isEmpty(), "the failed job is replaced");
        PlanRecord patched = queue.plan(plan).orElseThrow();
        assertEquals(3, patched.definition().nodes().size(), "two actions replace one failed action and keep the rest");
        assertTrue(patched.cursor().pendingActionPath().isEmpty()
                && patched.cursor().pendingJobId() == 0);
        assertEquals(
                0,
                patched.cursor().stack().getLast().nextIndex(),
                "the interpreter resumes at the first replacement action");

        PlanInterpreter.Transition firstReplacement = PlanInterpreter.advance(
                patched.definition(), patched.cursor(), facts(), new PlanInterpreter.ActionResult.None());
        var firstEmit = assertInstanceOf(PlanInterpreter.Event.EmitAction.class, firstReplacement.event());
        assertEquals("go_to", firstEmit.step().tool());
        queue.updatePlanCursor(plan, firstReplacement.cursor());
        Job firstNew = queue.addJob(plan, firstEmit.step());
        queue.updatePlanCursor(plan, queue.plan(plan).orElseThrow().cursor().withPendingJob(firstNew.id()));
        queue.finish(firstNew.id(), "ok");

        PlanInterpreter.Transition secondReplacement = PlanInterpreter.advance(
                patched.definition(),
                queue.plan(plan).orElseThrow().cursor(),
                facts(),
                new PlanInterpreter.ActionResult.Succeeded());
        var secondEmit = assertInstanceOf(PlanInterpreter.Event.EmitAction.class, secondReplacement.event());
        assertEquals("go_to", secondEmit.step().tool());
        queue.updatePlanCursor(plan, secondReplacement.cursor());
        Job secondNew = queue.addJob(plan, secondEmit.step());
        queue.updatePlanCursor(plan, queue.plan(plan).orElseThrow().cursor().withPendingJob(secondNew.id()));
        queue.finish(secondNew.id(), "ok");

        PlanInterpreter.Transition remaining = PlanInterpreter.advance(
                patched.definition(),
                queue.plan(plan).orElseThrow().cursor(),
                facts(),
                new PlanInterpreter.ActionResult.Succeeded());
        assertEquals(
                "jump",
                assertInstanceOf(PlanInterpreter.Event.EmitAction.class, remaining.event())
                        .step()
                        .tool(),
                "the original second step is preserved");
    }

    @Test
    void aRepairPrerequisiteKeepsTheFailedSupplyBeforeItsDependent() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        JsonObject obtainArgs = new JsonObject();
        obtainArgs.addProperty("item", "minecraft:raw_iron");
        obtainArgs.addProperty("count", 2);
        JsonObject giveArgs = new JsonObject();
        giveArgs.addProperty("item", "minecraft:raw_iron");
        giveArgs.addProperty("count", 2);
        QueuedStep obtain =
                new QueuedStep("obtain_item", obtainArgs, null, List.of(), GuardAction.WAIT, null, 1, List.of());
        QueuedStep give = new QueuedStep("give_items", giveArgs, null, List.of(), GuardAction.WAIT, null, 1, List.of());
        PlanDefinition definition = new PlanDefinition(List.of(new PlanNode.Action(obtain), new PlanNode.Action(give)));
        long plan = queue.addStructuredPlan("p", definition, PlanOptions.DEFAULT);
        PlanInterpreter.Transition emitted = PlanInterpreter.advance(
                definition, queue.plan(plan).orElseThrow().cursor(), facts(), new PlanInterpreter.ActionResult.None());
        PlanInterpreter.Event.EmitAction emit =
                assertInstanceOf(PlanInterpreter.Event.EmitAction.class, emitted.event());
        queue.updatePlanCursor(plan, emitted.cursor());
        Job failed = queue.addJob(plan, emit.step());
        queue.updatePlanCursor(plan, queue.plan(plan).orElseThrow().cursor().withPendingJob(failed.id()));
        queue.fail(failed.id(), "pickaxe durability is too low");

        var replaced = queue.replace(failed.id(), List.of(step("craft_item")));
        assertTrue(replaced.ok(), replaced.text());
        var nodes = queue.plan(plan).orElseThrow().definition().nodes();
        assertEquals(3, nodes.size(), "the prerequisite and the failed supply are both kept: " + nodes);
        assertEquals("craft_item", ((PlanNode.Action) nodes.get(0)).step().tool());
        assertEquals("obtain_item", ((PlanNode.Action) nodes.get(1)).step().tool());
        assertEquals("give_items", ((PlanNode.Action) nodes.get(2)).step().tool());
        assertEquals(
                "minecraft:raw_iron",
                ((PlanNode.Action) nodes.get(1)).step().argsView().get("item").getAsString(),
                "the kept step is the original supply step");
    }

    @Test
    void aFlatFailedStepIsReplacedWithoutLosingItsPendingSibling() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        long plan = queue.addPlan("p", List.of(step("craft_item"), step("jump")), PlanOptions.DEFAULT)
                .planId();
        Job failed = queue.jobsOfPlan(plan).getFirst();
        Job sibling = queue.jobsOfPlan(plan).get(1);
        queue.fail(failed.id(), "no route");

        assertTrue(PlanPatchPolicy.reject(queue, failed.id()).isEmpty());
        var replaced = queue.replace(failed.id(), List.of(step("go_to")));
        assertTrue(replaced.ok(), replaced.text());
        assertEquals(
                JobState.PENDING, queue.job(sibling.id()).orElseThrow().state(), "the pending sibling stays queued");
        assertEquals(2, queue.jobsOfPlan(plan).size(), "one job replaced the failed one beside the sibling");
        assertTrue(
                queue.jobsOfPlan(plan).stream()
                        .anyMatch(job -> job.tool().equals("go_to") && job.state() == JobState.PENDING),
                "the replacement runs in the same plan");
    }

    @Test
    void aFailedStructuredStepStaysProtected() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        var definition = new PlanDefinition(List.of(new PlanNode.Action(step())));
        long plan = queue.addStructuredPlan("p", definition, PlanOptions.DEFAULT);
        long job = queue.addJob(plan, step()).id();
        queue.fail(job, "no route");
        String refusal = PlanPatchPolicy.reject(queue, job).orElseThrow();
        assertTrue(refusal.contains("is already FAILED"), refusal);
        assertTrue(refusal.contains("cannot be replaced in place"), refusal);
        assertTrue(refusal.contains("queue_edit action=retry"), refusal);
        assertTrue(queue.retry(job).ok(), "the refused replacement's named action is the one that works");
        assertTrue(queue.job(job).orElseThrow().state() == JobState.PENDING, "retry returns the step to the queue");
    }

    @Test
    void anActiveStructuredFrameIsNotRewrittenBehindTheCursor() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        var definition = new PlanDefinition(List.of(new PlanNode.Action(step())));
        long plan = queue.addStructuredPlan("p", definition, PlanOptions.DEFAULT);
        long job = queue.addJob(plan, step()).id();
        assertTrue(PlanPatchPolicy.reject(queue, job).orElseThrow().contains("active structured frame"));
    }

    @Test
    void aPlanPreflightAcceptsWhatARepairCanStillApply() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        long plan = queue.addPlan("p", List.of(step()), PlanOptions.DEFAULT).planId();
        assertTrue(PlanPatchPolicy.rejectPlan(queue, plan).isEmpty(), "a pending flat step is repairable");

        long failed = queue.addPlan("f", List.of(step()), PlanOptions.DEFAULT).planId();
        queue.fail(queue.jobsOfPlan(failed).getFirst().id(), "no route");
        assertTrue(
                PlanPatchPolicy.rejectPlan(queue, failed).isEmpty(),
                "a failed flat step is still replaced by the legacy repair");

        long structured = queue.addStructuredPlan(
                "s", new PlanDefinition(List.of(new PlanNode.Action(step()))), PlanOptions.DEFAULT);
        assertTrue(
                PlanPatchPolicy.rejectPlan(queue, structured).isEmpty(),
                "a structured plan with no job yet is repaired as a whole tree");
    }

    @Test
    void aPlanPreflightRefusesAStartedFrameAndAFinishedPlan() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        long done = queue.addPlan("p", List.of(step()), PlanOptions.DEFAULT).planId();
        queue.finish(queue.jobsOfPlan(done).getFirst().id(), "ok");
        assertTrue(
                PlanPatchPolicy.rejectPlan(queue, done).orElseThrow().contains("already finished (done)"),
                "a proposal for a plan whose only step already succeeded cannot be applied");

        long structured = queue.addStructuredPlan(
                "s", new PlanDefinition(List.of(new PlanNode.Action(step()))), PlanOptions.DEFAULT);
        queue.addJob(structured, step());
        assertTrue(
                PlanPatchPolicy.rejectPlan(queue, structured).orElseThrow().contains("active structured frame"),
                "a started structured frame is never rewritten behind its cursor");

        assertTrue(
                PlanPatchPolicy.rejectPlan(queue, 999).orElseThrow().contains("unknown"), "an unknown plan is refused");
    }

    @Test
    void theRepairTargetIsTheFailedStepBeforeAPendingSuccessor() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        long plan =
                queue.addPlan("p", List.of(step(), step()), PlanOptions.DEFAULT).planId();
        List<Job> jobs = queue.jobsOfPlan(plan);
        queue.fail(jobs.getFirst().id(), "no route");
        assertTrue(
                PlanPatchPolicy.repairTarget(queue, plan).orElseThrow().id()
                        == jobs.getFirst().id(),
                "a repair replaces the failed step; patching the pending one behind it leaves the plan stuck");
        assertTrue(PlanPatchPolicy.rejectPlan(queue, plan).isEmpty(), "the preflight accepts what the target applies");

        long single = queue.addPlan("s", List.of(step()), PlanOptions.DEFAULT).planId();
        long only = queue.jobsOfPlan(single).getFirst().id();
        queue.fail(only, "no route");
        assertTrue(
                PlanPatchPolicy.repairTarget(queue, single).orElseThrow().id() == only,
                "a plan whose only step failed can still be repaired in place");
        assertTrue(PlanPatchPolicy.rejectPlan(queue, single).isEmpty(), "and its preflight agrees");
    }

    @Test
    void aPlanWithNoReplaceableStepHasNoRepairTarget() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        long done = queue.addPlan("p", List.of(step()), PlanOptions.DEFAULT).planId();
        queue.finish(queue.jobsOfPlan(done).getFirst().id(), "ok");
        assertTrue(PlanPatchPolicy.repairTarget(queue, done).isEmpty(), "a finished step is not repaired");
        assertTrue(PlanPatchPolicy.rejectPlan(queue, done).isPresent(), "and the preflight refuses the plan");
    }

    @Test
    void terminalAndUnknownJobsAreRejected() {
        JobQueue queue = new JobQueue(QueueLimits.DEFAULTS);
        long job = queue.addDirect(step()).id();
        queue.finish(job, "done");
        String refusal = PlanPatchPolicy.reject(queue, job).orElseThrow();
        assertTrue(refusal.contains("already finished (done)"), refusal);
        assertTrue(refusal.contains("queue the work again"), refusal);
        assertTrue(PlanPatchPolicy.reject(queue, 999).orElseThrow().contains("unknown"));
    }

    @Test
    void aRepairRemapsDependenciesPastPrunedSatisfiedStock() {
        GuardFacts facts = new GuardFacts() {
            @Override
            public int countItems(String idOrTag) {
                return "minecraft:cobblestone".equals(idOrTag) ? 3 : 0;
            }

            @Override
            public int emptySlots() {
                return 10;
            }

            @Override
            public float healthFraction() {
                return 1;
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
        };
        JsonObject cobble = new JsonObject();
        cobble.addProperty("item", "minecraft:cobblestone");
        cobble.addProperty("count", 3);
        JsonObject oak = new JsonObject();
        oak.addProperty("item", "minecraft:oak_log");
        oak.addProperty("count", 1);
        List<QueuedStep> replacement = List.of(
                new QueuedStep("obtain_item", cobble, null, List.of(), GuardAction.WAIT, null, 1, List.of()),
                new QueuedStep("obtain_item", oak, null, List.of(), GuardAction.WAIT, null, 1, List.of()),
                new QueuedStep(
                        "craft_item", new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of(1, 2)));

        List<QueuedStep> pruned = PlanPatchPolicy.withoutSatisfiedStock(replacement, facts);

        assertEquals(2, pruned.size(), pruned.toString());
        assertEquals("obtain_item", pruned.getFirst().tool());
        assertEquals("craft_item", pruned.getLast().tool());
        assertEquals(
                List.of(1),
                pruned.getLast().afterSteps(),
                "the pruned dependency is dropped and the surviving dependency is remapped");
    }

    @Test
    void aRepairRefusesADanglingDependency() {
        GuardFacts facts = new GuardFacts() {
            @Override
            public int countItems(String idOrTag) {
                return "minecraft:cobblestone".equals(idOrTag) ? 3 : 0;
            }

            @Override
            public int emptySlots() {
                return 10;
            }

            @Override
            public float healthFraction() {
                return 1;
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
        };
        JsonObject cobble = new JsonObject();
        cobble.addProperty("item", "minecraft:cobblestone");
        cobble.addProperty("count", 3);
        List<QueuedStep> replacement = List.of(
                new QueuedStep("obtain_item", cobble, null, List.of(), GuardAction.WAIT, null, 1, List.of()),
                new QueuedStep("craft_item", new JsonObject(), null, List.of(), GuardAction.WAIT, null, 1, List.of(2)));
        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class, () -> PlanPatchPolicy.withoutSatisfiedStock(replacement, facts));
        assertTrue(refused.getMessage().contains("depends on step 2"), refused.getMessage());
        assertTrue(refused.getMessage().contains("not an earlier step"), refused.getMessage());
    }

    @Test
    void aRepairDoesNotRecollectStockAlreadyVerified() {
        GuardFacts facts = new GuardFacts() {
            @Override
            public int countItems(String idOrTag) {
                return switch (idOrTag) {
                    case "minecraft:cobblestone" -> 3;
                    case "minecraft:stick" -> 2;
                    default -> 0;
                };
            }

            @Override
            public int emptySlots() {
                return 10;
            }

            @Override
            public float healthFraction() {
                return 1;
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
        };
        JsonObject cobble = new JsonObject();
        cobble.addProperty("item", "minecraft:cobblestone");
        cobble.addProperty("count", 3);
        JsonObject batchArgs = new JsonObject();
        JsonArray rows = new JsonArray();
        JsonObject satisfied = new JsonObject();
        satisfied.addProperty("item", "minecraft:stick");
        satisfied.addProperty("count", 2);
        JsonObject needed = new JsonObject();
        needed.addProperty("item", "minecraft:oak_log");
        needed.addProperty("count", 1);
        rows.add(satisfied);
        rows.add(needed);
        batchArgs.add("items", rows);
        List<QueuedStep> replacement = List.of(
                new QueuedStep("obtain_item", cobble, null, List.of(), GuardAction.WAIT, null, 1, List.of()),
                new QueuedStep("obtain_items", batchArgs, null, List.of(), GuardAction.WAIT, null, 1, List.of()),
                step("craft_item"));

        List<QueuedStep> pruned = PlanPatchPolicy.withoutSatisfiedStock(replacement, facts);

        assertEquals(2, pruned.size(), pruned.toString());
        assertEquals("obtain_items", pruned.getFirst().tool());
        assertEquals(
                1,
                pruned.getFirst().argsView().getAsJsonArray("items").size(),
                "only the unsupplied row remains: " + pruned.getFirst().argsView());
        assertEquals(
                "minecraft:oak_log",
                pruned.getFirst()
                        .argsView()
                        .getAsJsonArray("items")
                        .get(0)
                        .getAsJsonObject()
                        .get("item")
                        .getAsString());
        assertEquals("craft_item", pruned.getLast().tool());
    }
}
