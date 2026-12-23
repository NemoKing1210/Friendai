package dev.friendai.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.coordination.TeamObjective;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * A shared-objective branch is credited from its real receipt: a zero or absent effect cannot advance it, a partial
 * amount credits exactly what was measured, a different item proves nothing, and a build is confirmed by its
 * disposition because it has no countable line.
 */
class BranchEvidenceTest {
    private static Optional<TaskWorkResult> result(TaskWorkResult.Line... lines) {
        return Optional.of(new TaskWorkResult(List.of(lines), "done", "", "continue"));
    }

    private static TaskWorkResult.Line carried(String item, int requested, int verified) {
        return new TaskWorkResult.Line(item, requested, verified, TaskWorkResult.Evidence.CARRIED);
    }

    @Test
    void requestedCountIsReadFromArgumentsAndBatchItems() {
        var single = new com.google.gson.JsonObject();
        single.addProperty("item", "minecraft:cobblestone");
        single.addProperty("count", 16);
        assertEquals(16, BranchEvidence.requestedCount(single));

        var batch = new com.google.gson.JsonObject();
        var items = new com.google.gson.JsonArray();
        var first = new com.google.gson.JsonObject();
        first.addProperty("item", "minecraft:oak_log");
        first.addProperty("count", 4);
        items.add(first);
        var second = new com.google.gson.JsonObject();
        second.addProperty("item", "minecraft:stick");
        items.add(second);
        batch.add("items", items);
        assertEquals(5, BranchEvidence.requestedCount(batch));
        assertEquals(0, BranchEvidence.requestedCount(new com.google.gson.JsonObject()));
    }

    @Test
    void aMissingReceiptNeverAdvancesAQuantitativeBranch() {
        var evidence = BranchEvidence.of(
                TeamObjective.Role.GATHER, 4, "craft_item", "minecraft:oak_planks", true, Optional.empty());

        assertEquals(BranchEvidence.Verdict.NO_EVIDENCE, evidence.verdict());
        assertFalse(evidence.advances());
        assertEquals(0, evidence.verified());
    }

    @Test
    void aZeroEffectIsNotSuccessEvenWithAFullRequest() {
        var evidence = BranchEvidence.of(
                TeamObjective.Role.GATHER,
                4,
                "craft_item",
                "minecraft:oak_planks",
                true,
                result(carried("minecraft:oak_planks", 4, 0)));

        assertEquals(BranchEvidence.Verdict.NO_EVIDENCE, evidence.verdict());
        assertFalse(evidence.advances(), "a reported zero cannot stand in for the requested amount");
    }

    @Test
    void aFullReceiptCompletesTheBranch() {
        var evidence = BranchEvidence.of(
                TeamObjective.Role.GATHER,
                4,
                "craft_item",
                "minecraft:oak_planks",
                true,
                result(carried("minecraft:oak_planks", 4, 4)));

        assertEquals(BranchEvidence.Verdict.COMPLETE, evidence.verdict());
        assertEquals(4, evidence.verified());
        assertEquals("minecraft:oak_planks", evidence.itemId());
    }

    @Test
    void aPartialReceiptCreditsOnlyWhatWasMeasured() {
        var evidence = BranchEvidence.of(
                TeamObjective.Role.GATHER,
                8,
                "obtain_item",
                "minecraft:oak_log",
                true,
                result(carried("minecraft:oak_log", 8, 3)));

        assertEquals(BranchEvidence.Verdict.PARTIAL, evidence.verdict());
        assertEquals(3, evidence.verified());
        assertEquals(8, evidence.requested());
    }

    @Test
    void anotherItemProvesNothingForThisBranch() {
        var evidence = BranchEvidence.of(
                TeamObjective.Role.GATHER,
                4,
                "craft_item",
                "minecraft:oak_planks",
                true,
                Optional.of(new TaskWorkResult(
                        List.of(new TaskWorkResult.Line("minecraft:stick", 4, 4, TaskWorkResult.Evidence.CARRIED)),
                        "done",
                        "",
                        "continue")));

        assertEquals(BranchEvidence.Verdict.NO_EVIDENCE, evidence.verdict());
        assertEquals(0, evidence.verified());
    }

    @Test
    void theEvidenceKindMustMatchTheBranchRole() {
        // A gather branch is proven by what was carried, not by what was handed over.
        var carried = BranchEvidence.of(
                TeamObjective.Role.GATHER,
                2,
                "obtain_item",
                "minecraft:oak_log",
                true,
                result(carried("minecraft:oak_log", 2, 2)));
        assertEquals(BranchEvidence.Verdict.COMPLETE, carried.verdict());

        var handed = BranchEvidence.of(
                TeamObjective.Role.GATHER,
                2,
                "obtain_item",
                "minecraft:oak_log",
                true,
                Optional.of(new TaskWorkResult(
                        List.of(new TaskWorkResult.Line(
                                "minecraft:oak_log", 2, 2, TaskWorkResult.Evidence.HANDED_OVER)),
                        "done",
                        "",
                        "continue")));
        assertEquals(BranchEvidence.Verdict.NO_EVIDENCE, handed.verdict());
    }

    @Test
    void aBuildIsConfirmedByItsDispositionNotAQuantity() {
        var evidence = BranchEvidence.of(TeamObjective.Role.BUILD, 4, "build_structure", "", true, Optional.empty());

        assertEquals(BranchEvidence.Verdict.EFFECT_CONFIRMED, evidence.verdict());
        assertTrue(evidence.advances());
    }

    @Test
    void aFailedBranchCreditsNothing() {
        var evidence = BranchEvidence.of(
                TeamObjective.Role.GATHER,
                4,
                "craft_item",
                "minecraft:oak_planks",
                false,
                result(carried("minecraft:oak_planks", 4, 4)));

        assertEquals(BranchEvidence.Verdict.FAILED, evidence.verdict());
        assertFalse(evidence.advances(), "a failed terminal never credits its requested quantity");
    }
}
