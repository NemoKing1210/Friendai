package dev.friendai.agent.autonomy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.tools.ToolGroup;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class WishPlansTest {
    private static final AutonomySettings S = AutonomySettings.DEFAULTS;

    /** The catalog groups the wish templates actually name. */
    private static final Map<String, ToolGroup> TOOLS = Map.ofEntries(
            Map.entry("go_to_place", ToolGroup.PLACE),
            Map.entry("stay", ToolGroup.MOVEMENT),
            Map.entry("fell_tree", ToolGroup.GATHERING),
            Map.entry("obtain_item", ToolGroup.OBTAIN),
            Map.entry("farm", ToolGroup.FARMING),
            Map.entry("eat", ToolGroup.SURVIVAL),
            Map.entry("get_food", ToolGroup.SURVIVAL),
            Map.entry("build_structure", ToolGroup.STRUCTURE));

    private static List<String> tools(List<ReflexStep> steps) {
        return steps.stream().map(ReflexStep::tool).toList();
    }

    @Test
    void aWishIsReadTheWayTheSameWordsWouldBeOrdered() {
        assertTrue(
                WishPlans.groupsWanted("chop some wood").contains(ToolGroup.GATHERING),
                "a gathering verb names gathering");
        assertTrue(
                WishPlans.groupsWanted("build a tower").contains(ToolGroup.BLUEPRINT), "a build verb names blueprints");
        assertTrue(WishPlans.groupsWanted("").isEmpty(), "an empty wish names nothing");
        assertTrue(WishPlans.groupsWanted(null).isEmpty(), "a missing wish names nothing");
    }

    @Test
    void theAgendaNeedTemplateIsNotOfferedForTheWish() {
        AutonomyFacts facts = Facts.base().foodPoints(4).build();

        assertTrue(
                ReflexPlans.fallback(NeedKind.FOOD, facts).isPresent(),
                "the agenda need does have a template the defect used to queue");
        assertEquals(
                null,
                WishPlans.plan(Set.of(ToolGroup.CRAFTING), facts, S, null, TOOLS)
                        .orElse(null),
                "the wish's own words have no fixed template, so nothing is guessed on its behalf");
    }

    @Test
    void aGatheringWishGetsTheGatheringTemplate() {
        var plan = WishPlans.plan(
                        WishPlans.groupsWanted("chop some wood"), Facts.base().build(), S, null, TOOLS)
                .orElseThrow();

        assertEquals(List.of("fell_tree", "obtain_item"), tools(plan), "the wish is answered with wood");
        assertTrue(WishPlans.matches(Set.of(ToolGroup.GATHERING), TOOLS, plan), "the plan answers the wish");
    }

    @Test
    void aWishWithNoTemplateQueuesNothing() {
        assertEquals(
                null,
                WishPlans.plan(Set.of(ToolGroup.COMBAT), Facts.base().build(), S, null, TOOLS)
                        .orElse(null),
                "an order with no fixed template is the planner's job, not a guess");
    }

    @Test
    void aBuildingWishWithMaterialsHasARoofTemplate() {
        assertTrue(
                WishPlans.plan(
                                WishPlans.groupsWanted("build a tower"),
                                Facts.base().everything().cobblestone(80).build(),
                                S,
                                new LadderView("DIAMOND", List.of(), List.of()),
                                TOOLS)
                        .isPresent(),
                "a wish to build is answered by a roof the companion can actually raise");
    }

    @Test
    void aBuildingWishWithoutMaterialsQueuesNothing() {
        assertEquals(
                null,
                WishPlans.plan(
                                WishPlans.groupsWanted("build a tower"),
                                Facts.base().build(),
                                S,
                                new LadderView("DIAMOND", List.of(), List.of()),
                                TOOLS)
                        .orElse(null),
                "no carried blocks means no invented site");
    }

    @Test
    void aWithheldToolWithholdsTheWholeWishPlan() {
        AutonomySettings noBuilding = new AutonomySettings(
                S.enabled(),
                S.idleStart(),
                S.idleMinutes(),
                S.resumeAfterSec(),
                S.whileOffline(),
                S.shiftMinutes(),
                S.maxShiftsPerHour(),
                S.offlineShiftsPerHour(),
                S.failCooldownMin(),
                S.protectPlaces(),
                false,
                S.keepItems());

        assertEquals(
                null,
                WishPlans.plan(
                                WishPlans.groupsWanted("farm some wheat"),
                                Facts.base().home("home", 4).build(),
                                noBuilding,
                                null,
                                TOOLS)
                        .orElse(null),
                "a wish that can only be carried out by building waits while building is withheld");
        assertEquals(
                null,
                WishPlans.plan(
                                WishPlans.groupsWanted("build a tower"),
                                Facts.base().cobblestone(80).build(),
                                noBuilding,
                                new LadderView("DIAMOND", List.of(), List.of()),
                                TOOLS)
                        .orElse(null),
                "a shelter template is building too");
    }

    @Test
    void aStepWithoutAFactoryWithholdsThePlan() {
        Map<String, ToolGroup> withoutObtain = Map.of(
                "go_to_place", ToolGroup.PLACE,
                "stay", ToolGroup.MOVEMENT,
                "fell_tree", ToolGroup.GATHERING,
                "farm", ToolGroup.FARMING,
                "eat", ToolGroup.SURVIVAL,
                "get_food", ToolGroup.SURVIVAL,
                "build_structure", ToolGroup.STRUCTURE);

        assertEquals(
                null,
                WishPlans.plan(
                                WishPlans.groupsWanted("chop some wood"),
                                Facts.base().build(),
                                S,
                                null,
                                withoutObtain)
                        .orElse(null),
                "a template is queued whole or not at all");
    }

    @Test
    void aRefusalNamesTheWishAndStaysBounded() {
        assertTrue(WishPlans.refusal("build a tower").contains("build a tower"), "the owner hears their own wish");
        assertTrue(WishPlans.refusal("x".repeat(400)).length() <= 200, "the line stays inside one chat line");
        assertFalse(WishPlans.refusal("").isBlank(), "even an empty wish has an honest line");
    }
}
