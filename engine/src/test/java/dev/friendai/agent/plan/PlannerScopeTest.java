package dev.friendai.agent.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.tools.ToolGroup;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PlannerScopeTest {
    private static final Map<String, ToolGroup> TOOLS = Map.of(
            "mine_blocks", ToolGroup.GATHERING,
            "mine_block_at", ToolGroup.GATHERING,
            "wait", ToolGroup.BODY,
            "go_to_place", ToolGroup.PLACE);

    private static final Set<String> ALL_TOOLS = Set.copyOf(TOOLS.keySet());

    @Test
    void a_troubled_plan_keeps_only_the_groups_its_steps_use() {
        assertEquals(
                Set.of("mine_blocks", "mine_block_at", "go_to_place"),
                PlannerScope.toolNames(new PlanSubject.TroubledPlan(7, "boom"), TOOLS, Set.of("mine_blocks")));
    }

    @Test
    void aRepairCanFixMissingMaterialsTerrainAndTravelWithoutUnlockingUnrelatedWork() {
        Map<String, ToolGroup> tools = Map.of(
                "obtain_item", ToolGroup.OBTAIN,
                "mine_blocks", ToolGroup.GATHERING,
                "clear_area", ToolGroup.BUILDING,
                "go_to", ToolGroup.MOVEMENT,
                "craft_item", ToolGroup.CRAFTING,
                "breed_animals", ToolGroup.ANIMALS);
        Set<String> names =
                PlannerScope.toolNames(new PlanSubject.TroubledPlan(7, "no space"), tools, Set.of("obtain_item"));
        assertTrue(names.containsAll(Set.of("obtain_item", "mine_blocks", "clear_area", "go_to", "craft_item")));
        assertFalse(names.contains("breed_animals"));
    }

    /**
     * A plan replaced before its first job has no job to name its steps, so its declared tree supplies them: a build
     * held before it started keeps the build tool it was queued with, and still gains nothing outside the repair set.
     */
    @Test
    void aPlanReplacedBeforeItStartedKeepsTheToolsItsTreeDeclares() {
        Map<String, ToolGroup> tools = Map.of(
                "build_structure", ToolGroup.STRUCTURE,
                "mine_blocks", ToolGroup.GATHERING,
                "stay", ToolGroup.BODY,
                "breed_animals", ToolGroup.ANIMALS);

        Set<String> names = PlannerScope.toolNames(
                new PlanSubject.TroubledPlan(7, "boom"), tools, Set.of(), Set.of("build_structure"));

        assertTrue(names.contains("build_structure"), "the declared build step keeps its tool: " + names);
        assertTrue(names.contains("mine_blocks"), "the repair's recovery groups stay available");
        assertFalse(names.contains("breed_animals"), "an unrelated group is not unlocked: " + names);
    }

    @Test
    void an_owner_order_keeps_every_plannable_tool() {
        assertEquals(ALL_TOOLS, PlannerScope.toolNames(new PlanSubject.OwnerOrder("chop"), TOOLS, Set.of()));
    }

    @Test
    void an_active_goal_keeps_every_plannable_tool() {
        assertEquals(ALL_TOOLS, PlannerScope.toolNames(new PlanSubject.ActiveGoal(1, List.of()), TOOLS, Set.of()));
    }

    @Test
    void a_free_time_shift_keeps_every_plannable_tool() {
        assertEquals(ALL_TOOLS, PlannerScope.toolNames(new PlanSubject.FreeTimeShift(3), TOOLS, Set.of()));
    }

    @Test
    void theBuildingFamiliesAreTheOnesTheSwitchWithholds() {
        Map<String, ToolGroup> tools = Map.of(
                "place_block", ToolGroup.BUILDING,
                "build_structure", ToolGroup.BLUEPRINT,
                "build_special", ToolGroup.STRUCTURE,
                "use_block", ToolGroup.BUILDING,
                "farm", ToolGroup.FARMING,
                "mine_blocks", ToolGroup.GATHERING);
        assertEquals(
                Set.of("place_block", "build_structure", "build_special", "farm"),
                PlannerScope.buildingTools(tools, Set.of("farm")),
                "a registration that builds joins its family, and a family that only uses a block does not");
        assertTrue(PlannerScope.builds("build_structure", ToolGroup.BLUEPRINT));
        assertFalse(PlannerScope.builds("use_block", ToolGroup.BUILDING), "opening a door is not building");
        assertFalse(PlannerScope.builds("mine_blocks", ToolGroup.GATHERING));
        assertFalse(PlannerScope.builds("unknown", null));
    }

    @Test
    void aSimpleDeclaredStageShortlistsItsFamilyWhileAnUncertainStageKeepsEveryTool() {
        Map<String, ToolGroup> tools = Map.of(
                "obtain_item", ToolGroup.OBTAIN,
                "craft_item", ToolGroup.CRAFTING,
                "place_block", ToolGroup.BUILDING,
                "build_structure", ToolGroup.STRUCTURE,
                "breed_animals", ToolGroup.ANIMALS,
                "trade_item", ToolGroup.TRADING,
                "smelt_items", ToolGroup.COOKING,
                "wait", ToolGroup.BODY);

        Set<String> carry = PlannerScope.stageToolNames("carry 3 iron ingots", tools);
        assertTrue(carry.contains("obtain_item"), carry.toString());
        assertTrue(carry.contains("craft_item"), carry.toString());
        assertFalse(carry.contains("breed_animals"), carry.toString());
        assertFalse(carry.contains("trade_item"), carry.toString());

        Set<String> build = PlannerScope.stageToolNames("place torches around home", tools);
        assertTrue(build.contains("place_block") && build.contains("build_structure"), build.toString());
        assertFalse(build.contains("breed_animals"), build.toString());

        assertEquals(
                ALL_TOOLS,
                PlannerScope.stageToolNames(
                        "do whatever seems best?",
                        Map.of(
                                "mine_blocks", ToolGroup.GATHERING,
                                "mine_block_at", ToolGroup.GATHERING,
                                "wait", ToolGroup.BODY,
                                "go_to_place", ToolGroup.PLACE)));
        assertEquals(
                ALL_TOOLS, PlannerScope.stageToolNames("follow the leader", TOOLS), "crew work keeps the wider path");
    }
}
