package dev.friendai.agent.coordination;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.coordination.TeamAssignment.Cell;
import dev.friendai.agent.coordination.TeamAssignment.Decision;
import dev.friendai.agent.coordination.TeamAssignment.TeamOrder;
import dev.friendai.agent.coordination.TeamAssignment.WorkTarget;
import dev.friendai.agent.coordination.TeamAssignment.WorkerFacts;
import dev.friendai.agent.coordination.TeamAssignment.Workload;
import dev.friendai.foundation.companion.CompanionId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class WorkExperienceTest {
    private static CompanionId id(int n) {
        return new CompanionId(new UUID(0L, n));
    }

    @Test
    void onlyVerifiedProductiveOutcomesEarnGradualBoundedExperience() {
        var empty = WorkExperience.EMPTY;
        assertEquals(empty, WorkExperience.credit(empty, "place_block", 0), "no-op success earns nothing");
        assertEquals(empty, WorkExperience.credit(empty, "unknown_tool", 5), "unrecognized work earns nothing");
        var once = WorkExperience.credit(empty, "place_block", 2);
        assertEquals(1, once.level(WorkExperience.Category.BUILDING));
        var twice = WorkExperience.credit(once, "build_shelter", 4);
        assertEquals(2, twice.level(WorkExperience.Category.BUILDING));
        var maxed = twice;
        for (int i = 0; i < 40; i++) maxed = WorkExperience.credit(maxed, "place_block", 1);
        assertEquals(WorkExperience.MAX, maxed.level(WorkExperience.Category.BUILDING), "growth is bounded");
        assertTrue(WorkExperience.strengths(twice).toLowerCase().contains("building"));
        assertFalse(WorkExperience.strengths(empty).contains("building"));
    }

    @Test
    void verifiedHistoryIsASoftPreferenceButNeverBeatsEquipmentOrHealth() {
        var block = new WorkTarget("minecraft:overworld", new Cell(1, 2, 3), List.of(new Cell(1, 2, 3)));
        WorkerFacts experienced =
                new WorkerFacts(id(1), true, false, false, 3, 1, List.of(), 2, 0, 100, 20, 0, Map.of("MINING", 8));
        WorkerFacts fresh = new WorkerFacts(id(2), true, false, false, 4, 2, List.of(), 2, 0, 100, 20, 0, Map.of());
        Decision chosen = TeamAssignment.allocate(
                new TeamOrder(Workload.BLOCK_MINING, 1), List.of(fresh, experienced), List.of(block));
        assertEquals(experienced.id(), chosen.assignments().getFirst().worker(), "experience breaks an equal tie");

        WorkerFacts underEquipped =
                new WorkerFacts(id(1), true, false, false, 3, 1, List.of(), 0, 0, 100, 20, 0, Map.of("MINING", 8));
        WorkerFacts equipped = new WorkerFacts(id(2), true, false, false, 4, 2, List.of(), 2, 0, 100, 20, 0, Map.of());
        Decision toolWins = TeamAssignment.allocate(
                new TeamOrder(Workload.BLOCK_MINING, 1), List.of(underEquipped, equipped), List.of(block));
        assertEquals(
                equipped.id(),
                toolWins.assignments().getFirst().worker(),
                "an experienced body without the tool is still passed over");

        WorkerFacts injuredExperienced =
                new WorkerFacts(id(1), true, false, false, 3, 1, List.of(), 2, 0, 10, 20, 0, Map.of("MINING", 8));
        Decision healthyWins = TeamAssignment.allocate(
                new TeamOrder(Workload.BLOCK_MINING, 1), List.of(injuredExperienced, equipped), List.of(block));
        assertEquals(
                equipped.id(), healthyWins.assignments().getFirst().worker(), "health remains ahead of experience");
    }

    @Test
    void experienceSurvivesPersistenceAndUnknownCategoriesAreIgnored() {
        var evolved =
                WorkExperience.credit(WorkExperience.credit(WorkExperience.EMPTY, "mine_blocks", 5), "fell_tree", 4);
        var restored = WorkExperience.Experience.fromPersisted(evolved.persisted());
        assertEquals(evolved, restored);
        var tolerant = WorkExperience.Experience.fromPersisted(Map.of("MINING", 2, "FUTURE_TRADE", 9));
        assertEquals(2, tolerant.level(WorkExperience.Category.MINING));
    }
}
