package dev.friendai.presentation.companion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.friendai.execution.queue.FailurePolicy;
import dev.friendai.execution.queue.Guard;
import dev.friendai.execution.queue.GuardAction;
import dev.friendai.execution.queue.GuardFacts;
import dev.friendai.execution.queue.HoldKey;
import dev.friendai.execution.queue.JobQueue;
import dev.friendai.execution.queue.PlanDefinition;
import dev.friendai.execution.queue.PlanNode;
import dev.friendai.execution.queue.PlanOptions;
import dev.friendai.execution.queue.QueueHold;
import dev.friendai.execution.queue.QueueLimits;
import dev.friendai.execution.queue.QueuedStep;
import java.util.List;
import org.junit.jupiter.api.Test;

class QueueRowsTest {
    private static final GuardFacts FACTS = new GuardFacts() {
        @Override
        public int countItems(String idOrTag) {
            return 0;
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

    private static QueuedStep step(String tool, List<Guard> guards, List<Integer> after) {
        return new QueuedStep(tool, new JsonObject(), null, guards, GuardAction.WAIT, FailurePolicy.ASK, 1, after);
    }

    @Test
    void emptyQueueHasNoRows() {
        assertTrue(
                QueueRows.build(new JobQueue(QueueLimits.DEFAULTS), FACTS, null).isEmpty());
    }

    @Test
    void directJobsComeBeforePlansAndPlanStepsKeepTheirOrder() {
        JobQueue q = new JobQueue(QueueLimits.DEFAULTS);
        List<Long> ids = q.addPlan(
                        "build",
                        List.of(
                                step("mine_blocks", List.of(), List.of()),
                                step("place_block", List.of(new Guard.HasItem("minecraft:stone", 3)), List.of(1))),
                        PlanOptions.DEFAULT)
                .jobIds();
        long direct = q.addDirect(step("go_to", List.of(), List.of())).id();
        q.markRunning(ids.getFirst());

        List<QueueRow> rows = QueueRows.build(q, FACTS, "mining stone");

        assertEquals(
                List.of(direct, ids.get(0), ids.get(1)),
                rows.stream().map(QueueRow::id).toList());
        assertEquals("ready", rows.get(0).state());
        assertEquals("", rows.get(0).planGoal());
        assertEquals("running", rows.get(1).state());
        assertEquals("mining stone", rows.get(1).note());
        assertEquals("build", rows.get(1).planGoal());
        assertEquals("blocked", rows.get(2).state());
        assertTrue(rows.get(2).note().contains("depends on #" + ids.get(0)));
        assertEquals(List.of(ids.get(0)), rows.get(2).after());
    }

    @Test
    void aBlockedJobCarriesAStructuredNoteWithItsKeyAndArgs() {
        JobQueue q = new JobQueue(QueueLimits.DEFAULTS);
        List<Long> ids = q.addPlan(
                        "build",
                        List.of(
                                step("mine_blocks", List.of(), List.of()),
                                step("place_block", List.of(new Guard.HasItem("minecraft:stone", 3)), List.of(1))),
                        PlanOptions.DEFAULT)
                .jobIds();

        List<QueueRow> rows = QueueRows.build(q, FACTS, null);
        QueueRow blocked =
                rows.stream().filter(r -> r.id() == ids.get(1)).findFirst().orElseThrow();
        QueueNote message = blocked.noteMessage();
        assertTrue(message.present(), "a blocked row carries a structured note");
        assertEquals("friendai.queue.note.depends", message.key(), message.toString());
        assertEquals(Long.toString(ids.get(0)), message.args().getFirst(), "the dependency id is an argument");
        assertTrue(message.fallback().contains("depends on #" + ids.get(0)), message.fallback());
        assertEquals(blocked.note(), message.text(), "the English note matches the model-facing sentence");
    }

    @Test
    void aReadyJobCarriesNoNote() {
        JobQueue q = new JobQueue(QueueLimits.DEFAULTS);
        q.addDirect(step("go_to", List.of(), List.of()));
        QueueRow row = QueueRows.build(q, FACTS, null).getFirst();
        assertEquals("ready", row.state());
        assertTrue(!row.noteMessage().present(), "a ready job has no waiting reason: " + row.noteMessage());
    }

    @Test
    void aPlanHoldNamesATranslatableKey() {
        JobQueue q = new JobQueue(QueueLimits.DEFAULTS);
        q.addStructuredPlan(
                new PlanDefinition(List.of(new PlanNode.Action(step("go_to", List.of(), List.of())))),
                PlanOptions.DEFAULT);
        q.setHold(HoldKey.plan(1), QueueHold.pause("owner"));

        QueueRow planRow = QueueRows.build(q, FACTS, null).stream()
                .filter(r -> r.planId() == 1)
                .findFirst()
                .orElseThrow();
        assertEquals(
                "friendai.queue.note.plan_hold",
                planRow.noteMessage().key(),
                planRow.noteMessage().toString());
        assertTrue(
                planRow.noteMessage().fallback().contains("paused (owner)"),
                planRow.noteMessage().fallback());
    }

    @Test
    void rowCountIsBounded() {
        JobQueue q = new JobQueue(new QueueLimits(QueueRows.MAX_ROWS + 20, 4, 8, 4096, 4));
        for (int i = 0; i < QueueRows.MAX_ROWS + 20; i++) {
            q.addDirect(step("stay", List.of(), List.of()));
        }
        assertEquals(QueueRows.MAX_ROWS, QueueRows.build(q, FACTS, null).size());
    }

    @Test
    void aConditionalPlanRowNamesItsOwnHoldAndNotAJobNumber() {
        JobQueue q = new JobQueue(QueueLimits.DEFAULTS);
        q.addStructuredPlan(
                new PlanDefinition(List.of(new PlanNode.Action(step("go_to", List.of(), List.of())))),
                PlanOptions.DEFAULT);
        q.addDirect(step("stay", List.of(), List.of()));
        q.setHold(HoldKey.plan(1), QueueHold.pause("owner"));

        List<QueueRow> rows = QueueRows.build(q, FACTS, null);

        QueueRow planRow =
                rows.stream().filter(r -> r.planId() == 1).findFirst().orElseThrow();
        assertTrue(planRow.note().contains("paused (owner)"), planRow.note());
        QueueRow jobRow = rows.stream().filter(r -> r.id() == 1).findFirst().orElseThrow();
        assertEquals("ready", jobRow.state(), "the job numbered like the plan is not held");
    }

    /** A direct job whose first attempt failed and whose retry budget still has room. */
    private static JobQueue failedOnce(String reason) {
        JobQueue q = new JobQueue(QueueLimits.DEFAULTS);
        long id = q.addDirect(new QueuedStep(
                        "move_items",
                        new JsonObject(),
                        null,
                        List.of(),
                        GuardAction.WAIT,
                        FailurePolicy.ASK,
                        3,
                        List.of()))
                .id();
        q.markRunning(id);
        q.fail(id, reason);
        return q;
    }

    private static QueueRow only(JobQueue q) {
        List<QueueRow> rows = QueueRows.build(q, FACTS, null);
        assertEquals(1, rows.size(), "one job, one row");
        return rows.getFirst();
    }

    @Test
    void aBackoffRowKeepsItsLastFailure() {
        QueueRow row = only(failedOnce("destination chest is full"));
        assertEquals("blocked", row.state());
        assertTrue(row.note().contains("retries in"), row.note());
        assertTrue(row.note().contains("last attempt: destination chest is full"), row.note());
    }

    @Test
    void aReadyRetryStillNamesTheLastFailure() {
        JobQueue q = failedOnce("destination chest is full");
        long deadline = q.jobs().getFirst().retryAtTick();
        while (q.clock() < deadline) q.advanceClock();
        QueueRow row = only(q);
        assertEquals("ready", row.state());
        assertEquals("last attempt: destination chest is full", row.note());
    }

    @Test
    void aRunningHoldIsStructuredAndStillCarriesTheRunningNote() {
        JobQueue q = new JobQueue(QueueLimits.DEFAULTS);
        long id = q.addDirect(step("mine_blocks", List.of(), List.of())).id();
        q.markRunning(id);
        q.setHold(HoldKey.job(id), QueueHold.pause("owner asked to wait"));

        QueueRow row = QueueRows.build(q, FACTS, "mining stone").getFirst();

        assertTrue(row.note().contains("mining stone"), "the running description stays in the English note");
        assertTrue(row.note().contains("paused"), row.note());
        assertEquals(
                "friendai.queue.note.running_hold",
                row.noteMessage().key(),
                "a running hold is a structured note so a non-English client translates its frame");
    }

    @Test
    void aHeldPlanRowKeepsThePlanPrefixInItsEnglishFallback() {
        JobQueue q = new JobQueue(QueueLimits.DEFAULTS);
        long planId = q.addPlan(
                        "build",
                        List.of(new QueuedStep(
                                "place_block",
                                new JsonObject(),
                                null,
                                List.of(),
                                GuardAction.WAIT,
                                FailurePolicy.ASK,
                                3,
                                List.of())),
                        PlanOptions.DEFAULT)
                .planId();
        q.setHold(HoldKey.plan(planId), QueueHold.pause("owner asked to wait"));

        // The held job row carries the plan's own note, whose English fallback is what the queue text shows.
        QueueRow planRow = QueueRows.build(q, FACTS, null).stream()
                .filter(r -> r.planId() > 0)
                .findFirst()
                .orElseThrow();

        assertTrue(
                planRow.noteMessage().key().equals("friendai.queue.note.plan_hold"),
                "a held plan's job row is a structured plan hold: " + planRow.noteMessage());
        assertTrue(
                planRow.noteMessage().fallback().startsWith("plan "),
                "the English fallback keeps the plan prefix the queue text has always shown: "
                        + planRow.noteMessage().fallback());
    }

    @Test
    void aFreshBlockedRowExplainsOnlyItsWait() {
        JobQueue q = new JobQueue(QueueLimits.DEFAULTS);
        q.addDirect(step("mine_blocks", List.of(new Guard.HasItem("minecraft:stone", 3)), List.of()));
        QueueRow row = only(q);
        assertEquals("blocked", row.state());
        assertTrue(row.note().contains("waits for"), row.note());
        assertTrue(!row.note().contains("last attempt"), row.note());
    }

    @Test
    void aConditionalPlanWaitingForUnreadableEvidenceNamesTheFact() {
        JobQueue q = new JobQueue(QueueLimits.DEFAULTS);
        q.addStructuredPlan(
                "check the site",
                new PlanDefinition(List.of(new PlanNode.Conditional(
                        new Guard.Not(new Guard.BlockAt("minecraft:stone", 4, 64, 4)),
                        List.of(new PlanNode.Action(step("place_block", List.of(), List.of()))),
                        List.of(new PlanNode.Action(step("mine_blocks", List.of(), List.of())))))),
                PlanOptions.DEFAULT);
        GuardFacts unknown = new GuardFacts() {
            @Override
            public int countItems(String idOrTag) {
                return 0;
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

            @Override
            public Boolean blockAtOrNull(String idOrTag, int x, int y, int z) {
                return null;
            }
        };

        List<QueueRow> rows = QueueRows.build(q, unknown, null);
        QueueRow row = rows.getFirst();
        assertEquals("active", row.state());
        assertTrue(row.note().contains("cannot tell yet whether"), row.note());
        assertTrue(row.note().contains("minecraft:stone"), row.note());
        assertTrue(rows.size() == 1, "no branch emitted a job: " + rows.size());
    }

    @Test
    void aPlanWithMaterializedJobsStillShowsItsHeaderRow() {
        JobQueue q = new JobQueue(QueueLimits.DEFAULTS);
        PlanDefinition plan = new PlanDefinition(java.util.List.of(
                new PlanNode.Action(step("a", java.util.List.of(), java.util.List.of())),
                new PlanNode.Action(step("b", java.util.List.of(), java.util.List.of()))));
        long planId = q.addStructuredPlan(plan, PlanOptions.DEFAULT);
        q.addJob(planId, step("a", java.util.List.of(), java.util.List.of()));

        List<QueueRow> rows = QueueRows.build(q, FACTS, null);

        assertTrue(
                rows.stream().anyMatch(row -> row.planId() == planId && "Conditional plan".equals(row.tool())),
                "a live plan keeps its progress header while its job rows render below: " + rows);
    }

    @Test
    void anInexactPathShowsNoConfidentRatio() {
        JobQueue q = new JobQueue(QueueLimits.DEFAULTS);
        // An UNKNOWN guard means the interpreter cannot settle the arm: showing a fraction would claim knowledge.
        PlanDefinition plan = new PlanDefinition(java.util.List.of(new PlanNode.Conditional(
                new Guard.OwnerOnline(),
                java.util.List.of(new PlanNode.Action(step("a", java.util.List.of(), java.util.List.of()))),
                java.util.List.of())));
        long planId = q.addStructuredPlan(plan, PlanOptions.DEFAULT);
        GuardFacts unknownItems = new GuardFacts() {
            @Override
            public int countItems(String idOrTag) {
                return 4;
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
        List<QueueRow> rows = QueueRows.build(q, unknownItems, null);
        QueueRow row =
                rows.stream().filter(r -> r.planId() == planId).findFirst().orElseThrow();

        assertFalse(row.hasProgress(), "an exact ratio needs an exact path: " + row);
    }

    @Test
    void aStructuredPlanRowCarriesItsRealCursorProgress() {
        JobQueue q = new JobQueue(QueueLimits.DEFAULTS);
        // Five actions behind an owner_online condition the facts settle TRUE, so the first advance emits the first
        // action and the cursor moves past it before any job of the plan is materialized.
        PlanDefinition plan = new PlanDefinition(java.util.List.of(new PlanNode.Conditional(
                new Guard.OwnerOnline(),
                java.util.List.of(
                        new PlanNode.Action(step("a", List.of(), List.of())),
                        new PlanNode.Action(step("b", List.of(), List.of())),
                        new PlanNode.Action(step("c", List.of(), List.of())),
                        new PlanNode.Action(step("d", List.of(), List.of())),
                        new PlanNode.Action(step("e", List.of(), List.of()))),
                java.util.List.of())));
        long planId = q.addStructuredPlan(plan, PlanOptions.DEFAULT);
        GuardFacts online = new GuardFacts() {
            @Override
            public int countItems(String idOrTag) {
                return 0;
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

            @Override
            public Boolean ownerOnline() {
                return true;
            }
        };
        var first = dev.friendai.execution.queue.PlanInterpreter.advance(
                plan,
                dev.friendai.execution.queue.PlanCursor.start(0, 0),
                online,
                new dev.friendai.execution.queue.PlanInterpreter.ActionResult.None());
        // Complete the emitted first action so one of the five steps is really done and four remain.
        var second = dev.friendai.execution.queue.PlanInterpreter.advance(
                plan,
                first.cursor(),
                online,
                new dev.friendai.execution.queue.PlanInterpreter.ActionResult.Succeeded());
        q.updatePlanCursor(planId, second.cursor());

        List<QueueRow> rows = QueueRows.build(q, online, null);
        QueueRow planRow =
                rows.stream().filter(r -> r.planId() == planId).findFirst().orElseThrow();

        assertTrue(planRow.hasProgress(), "a measured structured plan must carry a progress ratio: " + planRow);
        assertEquals(5, planRow.progressTotal());
        assertEquals(1, planRow.progressDone(), "one completed step of five: " + planRow);
    }
}
