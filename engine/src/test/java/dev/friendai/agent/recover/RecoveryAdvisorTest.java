package dev.friendai.agent.recover;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RecoveryAdvisorTest {
    private final RecoveryAdvisor advisor = new RecoveryAdvisor();

    @Test
    void missingItemSuggestsObtainItem() {
        Diagnosis d = advisor.diagnose("build_structure", "missing materials: 3 × minecraft:iron_ingot", Set.of());
        assertEquals(FailureKind.MISSING_ITEM, d.kind());
        assertEquals("missing 3 minecraft:iron_ingot", d.detail());
        assertEquals(List.of("obtain_item minecraft:iron_ingot"), d.remedies());
        assertFalse(d.needsPlayer());
    }

    @Test
    void aMissingSupportNeverTellsTheModelToPlaceAnUnsupportedCell() {
        Diagnosis missing = advisor.diagnose(
                "build_structure", "6 70 -44 needs a block at 6 65 -44 that the blueprint does not provide", Set.of());
        assertEquals(FailureKind.UNREACHABLE, missing.kind());
        assertFalse(
                missing.remedies().stream().anyMatch(r -> r.contains("place the block at")),
                missing.remedies().toString());
        assertTrue(
                missing.remedies().stream().anyMatch(r -> r.contains("different origin")),
                missing.remedies().toString());

        Diagnosis changed = advisor.diagnose(
                "build_structure",
                "the site changed while gathering materials: the ground under the build site moved; choose another "
                        + "build site, or restore the ground and resume the build",
                Set.of());
        assertEquals("the build site changed", changed.detail());
        assertTrue(
                changed.remedies().contains("choose another build site"),
                changed.remedies().toString());
        assertFalse(
                changed.remedies().stream().anyMatch(r -> r.contains("place the block at")),
                changed.remedies().toString());
    }

    @Test
    void missingTreeScaffoldNamesBothSafeMaterialChoices() {
        Diagnosis d = advisor.diagnose(
                "fell_tree",
                "I need 1 blocks of dirt or cobblestone to climb the oak tree, I have 0 in 1 ticks",
                Set.of());

        assertEquals(FailureKind.MISSING_ITEM, d.kind());
        assertEquals("missing scaffold blocks: 1", d.detail());
        assertEquals(List.of("obtain_item minecraft:dirt", "obtain_item minecraft:cobblestone"), d.remedies());
        assertFalse(d.needsPlayer());
    }

    @Test
    void exhaustedLocalFoodSearchDoesNotClaimFoodIsUnavailableEverywhere() {
        Diagnosis d = advisor.diagnose(
                "obtain_item",
                "I can't find any food here: no food in chests, no crops, no animals and no way to fish",
                Set.of());

        assertEquals(FailureKind.RESOURCE_NOT_FOUND, d.kind());
        assertEquals("no food source in the local search area", d.detail());
        assertTrue(d.remedies().isEmpty());
        assertFalse(d.needsPlayer());
    }

    @Test
    void rawFoodWithoutFuelIsAPrerequisiteNotAnEmptyLandscape() {
        Diagnosis d = advisor.diagnose(
                "get_food",
                "I have raw minecraft:porkchop but no fuel to cook it, and nothing else to eat is nearby",
                Set.of());

        assertEquals(FailureKind.PREREQUISITE, d.kind());
        assertEquals("raw food needs fuel: minecraft:porkchop", d.detail());
        assertTrue(
                d.remedies().stream().anyMatch(r -> r.contains("coal")),
                d.remedies().toString());
        assertFalse(d.needsPlayer());
    }

    @Test
    void anExhaustedRepeatNamesItsRemainingWorkRemedy() {
        Diagnosis d = advisor.diagnose("plan", "repeat limit reached at 4/4 before 16 minecraft:oak_log", Set.of());

        assertEquals(FailureKind.RESOURCE_NOT_FOUND, d.kind());
        assertTrue(d.detail().contains("repeat"), d.detail());
        assertTrue(
                d.remedies().stream().anyMatch(r -> r.contains("remaining")),
                d.remedies().toString());
        assertFalse(d.needsPlayer());
    }

    @Test
    void noPathIsUnreachable() {
        Diagnosis d = advisor.diagnose("go_to", "can't reach 10 64 -3", Set.of());
        assertEquals(FailureKind.UNREACHABLE, d.kind());
        assertFalse(d.remedies().isEmpty());
    }

    @Test
    void missingPickaxeIsNoTool() {
        Diagnosis d = advisor.diagnose("farm", "missing hoe", Set.of());
        assertEquals(FailureKind.NO_TOOL, d.kind());
        assertTrue(d.remedies().get(0).contains("hoe"), d.remedies().toString());
    }

    @Test
    void noOreInRadiusIsResourceNotFoundWithSearchRemedy() {
        Diagnosis d = advisor.diagnose("fish", "no open water nearby", Set.of());
        assertEquals(FailureKind.RESOURCE_NOT_FOUND, d.kind());
        assertTrue(
                d.remedies().stream().anyMatch(r -> r.startsWith("search_resource")),
                d.remedies().toString());
    }

    @Test
    void acquisitionAndMiningSummariesGetTypedDiagnoses() {
        Diagnosis repeated = advisor.diagnose(
                "obtain_items",
                "couldn't get 9 minecraft:iron_ingot: repeat of explore up to 64 blocks around for "
                        + "minecraft:cobblestone changed nothing",
                Set.of());
        assertNotEquals(FailureKind.UNKNOWN, repeated.kind());
        assertEquals("the search made no progress", repeated.detail());
        assertFalse(repeated.remedies().isEmpty());

        Diagnosis pickaxe = advisor.diagnose(
                "search_resource",
                "not ready for resource search: need a suitable durable pickaxe (carried 131 of 160 durability"
                        + " for deep mining, 29 short, bring 1 more pickaxe, 2 in total)",
                Set.of());
        assertEquals(FailureKind.NO_TOOL, pickaxe.kind());
        assertTrue(pickaxe.detail().contains("29"), pickaxe.detail());
        assertEquals(
                List.of("obtain_item minecraft:stone_pickaxe count 2", "craft_item minecraft:stone_pickaxe count 1"),
                pickaxe.remedies());
        assertFalse(pickaxe.needsPlayer());

        Diagnosis cap = advisor.diagnose(
                "excavate",
                "mined 63 blocks in the stair; stopped: the search limit was reached (fallback descents capped at 3)",
                Set.of());
        assertEquals(FailureKind.UNREACHABLE, cap.kind());
        assertEquals("the dig ran out of safe descents", cap.detail());
        assertFalse(cap.remedies().isEmpty());

        Diagnosis reach = advisor.diagnose(
                "excavate",
                "mined 15 blocks in the stair and took 15 minecraft:cobblestone; stopped: a cell cannot be reached safely",
                Set.of());
        assertEquals(FailureKind.UNREACHABLE, reach.kind());
        assertTrue(
                reach.remedies().stream().anyMatch(r -> r.startsWith("mine_block_at ")),
                reach.remedies().toString());

        Diagnosis stuck = advisor.diagnose(
                "obtain_item",
                "stuck at explore down to Y 16 for minecraft:deepslate_iron_ore: no confirmed evidence",
                Set.of());
        assertEquals(FailureKind.RESOURCE_NOT_FOUND, stuck.kind());
        assertTrue(
                stuck.remedies().stream().anyMatch(r -> r.startsWith("search_resource ")),
                stuck.remedies().toString());
    }

    @Test
    void pickaxeAdviceAsksForTheTotalAndAdditionalCountsFromTheShortfall() {
        Diagnosis none = advisor.diagnose(
                "search_resource",
                "not ready for resource search: need a suitable durable pickaxe (carried 0 of 160 durability"
                        + " for deep mining, 160 short, bring 2 more pickaxes, 2 in total)",
                Set.of());
        assertEquals(
                List.of("obtain_item minecraft:stone_pickaxe count 2", "craft_item minecraft:stone_pickaxe count 2"),
                none.remedies());

        Diagnosis worn = advisor.diagnose(
                "search_resource",
                "not ready for resource search: need a suitable durable pickaxe (carried 10 of 160 durability"
                        + " for deep mining, 150 short, bring 2 more pickaxes, 3 in total)",
                Set.of());
        assertEquals(
                List.of("obtain_item minecraft:stone_pickaxe count 3", "craft_item minecraft:stone_pickaxe count 2"),
                worn.remedies());

        Diagnosis repeated = advisor.diagnose(
                "search_resource",
                "not ready for resource search: need a suitable durable pickaxe (carried 10 of 160 durability"
                        + " for deep mining, 150 short, bring 2 more pickaxes, 3 in total)",
                Set.of("obtain_item minecraft:stone_pickaxe count 3"));
        assertEquals(List.of("craft_item minecraft:stone_pickaxe count 2"), repeated.remedies());
        assertEquals(1, repeated.repeatedRemedies());
    }

    @Test
    void anOldPickaxeRefusalWithoutAmountsStillAdvisesObtainingOne() {
        Diagnosis pickaxe = advisor.diagnose(
                "search_resource",
                "not ready for resource search: need a suitable durable pickaxe (160 durability in total for deep mining)",
                Set.of());
        assertEquals(FailureKind.NO_TOOL, pickaxe.kind());
        assertEquals("no suitable pickaxe", pickaxe.detail());
        assertEquals(
                List.of("obtain_item minecraft:stone_pickaxe", "craft_item minecraft:stone_pickaxe"),
                pickaxe.remedies());
    }

    @Test
    void prerequisiteExploreDisabledAndNoSourceAreDistinctDiagnoses() {
        Diagnosis furnace =
                advisor.diagnose("obtain_item", "no plan: needs a furnace for minecraft:cooked_beef", Set.of());
        assertEquals(FailureKind.PREREQUISITE, furnace.kind());
        assertEquals("needs a furnace", furnace.detail());
        assertFalse(furnace.remedies().isEmpty());

        Diagnosis hunt = advisor.diagnose(
                "obtain_item", "no plan: needs a hunt for minecraft:cooked_beef: no minecraft:cow nearby", Set.of());
        assertEquals(FailureKind.PREREQUISITE, hunt.kind());
        assertEquals("needs a hunt minecraft:cow", hunt.detail());
        assertFalse(hunt.remedies().isEmpty());

        Diagnosis exploreOff = advisor.diagnose(
                "obtain_item",
                "can't get 8 minecraft:cobblestone here: missing: 8 × minecraft:cobblestone (exploring is off)",
                Set.of());
        assertEquals(FailureKind.EXPLORE_DISABLED, exploreOff.kind());
        assertEquals("explore disabled", exploreOff.detail());
        assertFalse(exploreOff.remedies().isEmpty());

        Diagnosis noSource = advisor.diagnose(
                "obtain_item", "no plan: no source for minecraft:cobblestone within 24 blocks", Set.of());
        assertEquals(FailureKind.NO_SOURCE, noSource.kind());
        assertEquals("no source for minecraft:cobblestone", noSource.detail());
        assertTrue(
                noSource.remedies().stream().anyMatch(remedy -> remedy.startsWith("search_resource ")),
                noSource.remedies().toString());

        Diagnosis generic = advisor.diagnose(
                "obtain_item", "can't get 3 minecraft:stone here: missing: 3 × minecraft:stone", Set.of());
        assertEquals(FailureKind.RESOURCE_NOT_FOUND, generic.kind());
    }

    @Test
    void failedShiftBlockersGetTypedDiagnoses() {
        Diagnosis night = advisor.diagnose(
                "", "stuck at explore for #minecraft:logs: it is night and there is no shelter", Set.of());
        assertEquals(FailureKind.DANGER, night.kind());
        assertEquals("night without shelter", night.detail());
        assertTrue(
                night.remedies().stream().anyMatch(r -> r.contains("shelter")),
                night.remedies().toString());
        assertFalse(night.needsPlayer());

        Diagnosis directNight = advisor.diagnose("find_target", "it is night and there is no shelter", Set.of());
        assertEquals(FailureKind.DANGER, directNight.kind());
        assertEquals("night without shelter", directNight.detail());

        Diagnosis pickup = advisor.diagnose(
                "obtain_item",
                "stuck at pick up 16 × minecraft:cobblestone: picked up 0 items; 9 left on the ground where I could"
                        + " not reach them in time",
                Set.of());
        assertEquals(FailureKind.UNREACHABLE, pickup.kind());
        assertEquals("pickup left drops on the ground", pickup.detail());
        assertFalse(pickup.remedies().isEmpty());
        assertFalse(pickup.needsPlayer());

        Diagnosis standing = advisor.diagnose("place_block", "something is standing at -508 75 57", Set.of());
        assertEquals(FailureKind.UNREACHABLE, standing.kind());
        assertTrue(standing.detail().contains("-508 75 57"), standing.detail());
        assertFalse(standing.remedies().isEmpty());

        Diagnosis timeout = advisor.diagnose(
                "obtain_items",
                "waited 150s, past the 150s it allowed: step 1/40 explore for #minecraft:logs have=0/64 tries=1",
                Set.of());
        assertEquals(FailureKind.UNREACHABLE, timeout.kind());
        assertTrue(timeout.detail().contains("time limit"), timeout.detail());
        assertFalse(timeout.remedies().isEmpty());

        Diagnosis food = advisor.diagnose(
                "",
                "no plan: no local food source (cooking=carried, chest=16) and no safe food can be obtained from here",
                Set.of());
        assertEquals(FailureKind.RESOURCE_NOT_FOUND, food.kind());
        assertTrue(food.detail().contains("food"), food.detail());
    }

    @Test
    void unrecognizedTextIsUnknownWithNoRemedies() {
        Diagnosis d = advisor.diagnose("stay", "the moon is in the wrong phase", Set.of());
        assertEquals(FailureKind.UNKNOWN, d.kind());
        assertTrue(d.remedies().isEmpty());
        assertFalse(d.needsPlayer());
    }

    @Test
    void remedyAlreadyTriedIsNotSuggestedAgainAndEscalates() {
        Diagnosis d = advisor.diagnose(
                "build_structure",
                "missing materials: 3 × minecraft:iron_ingot",
                Set.of("obtain_item minecraft:iron_ingot"));
        assertTrue(d.remedies().isEmpty());
        assertTrue(d.needsPlayer(), "with every remedy tried only the player can help");
    }

    @Test
    void aTriedRemedyIsCountedAsRepeatedAndAFreshOneIsNot() {
        Diagnosis fresh = advisor.diagnose("build_structure", "missing materials: 3 × minecraft:iron_ingot", Set.of());
        assertEquals(0, fresh.repeatedRemedies(), "nothing was tried, so nothing repeated");

        Diagnosis repeated = advisor.diagnose(
                "build_structure",
                "missing materials: 3 × minecraft:iron_ingot",
                Set.of("obtain_item minecraft:iron_ingot"));
        assertEquals(1, repeated.repeatedRemedies());

        Diagnosis twice = advisor.diagnose(
                "go_to", "can't reach 1 2 3", Set.of("go_to a closer open spot first", "try a different target"));
        assertEquals(2, twice.repeatedRemedies(), "each dropped remedy is one repeat");
    }

    @Test
    void aBuildRemedyIsMatchedAfterItsTriedWording() {
        Diagnosis d = advisor.diagnose(
                "build_structure", "4 65 -7 is inside the house place \"home\" (r=8)", Set.of("build outside home"));
        assertEquals(1, d.repeatedRemedies(), "the lesson stored the build wording, so it must be matched");
        assertTrue(d.remedies().isEmpty());
        assertTrue(d.needsPlayer());
    }

    @Test
    void protectedAreaNeedsThePlayer() {
        Diagnosis d = advisor.diagnose("build_structure", "10 64 -3 is protected", Set.of());
        assertEquals(FailureKind.FORBIDDEN, d.kind());
        assertTrue(d.needsPlayer());
    }

    @Test
    void aPlaceRefusalTellsTheModelWhereToMineInstead() {
        Diagnosis d = advisor.diagnose("mine_blocks", "24 68 17 is inside the house place \"home\" (r=32)", Set.of());
        assertEquals(FailureKind.RESOURCE_NOT_FOUND, d.kind());
        assertEquals(List.of("mine outside home"), d.remedies());
        assertFalse(d.needsPlayer(), "a place it can leave is not an owner decision");
    }

    @Test
    void serverProtectionComesWithAWayOut() {
        Diagnosis d = advisor.diagnose(
                "mine_block_at", "24 68 17 is protected by the server (spawn protection or a world rule)", Set.of());
        assertEquals(FailureKind.FORBIDDEN, d.kind());
        assertFalse(d.remedies().isEmpty());
        assertFalse(d.needsPlayer(), "the model must try the nearest legal block first");
    }

    @Test
    void theBlockUnderTheFeetSuggestsANeighbour() {
        Diagnosis d = advisor.diagnose("mine_block_at", "24 68 17 is the block I am standing on", Set.of());
        assertEquals(FailureKind.UNREACHABLE, d.kind());
        assertTrue(
                d.remedies().contains("mine a neighbouring block instead"),
                d.remedies().toString());
        assertFalse(d.needsPlayer());
    }

    @Test
    void theBreakListAndAnUnbreakableBlockHaveTheirOwnAdvice() {
        Diagnosis listed = advisor.diagnose("mine_blocks", "24 68 17 is on the break list (minecraft:stone)", Set.of());
        assertEquals(FailureKind.FORBIDDEN, listed.kind());
        assertTrue(
                listed.remedies().getFirst().contains("not on the break list"),
                listed.remedies().toString());
        assertFalse(listed.needsPlayer());

        Diagnosis bedrock = advisor.diagnose(
                "mine_block_at", "minecraft:bedrock at 24 68 17 cannot be broken (minecraft:bedrock)", Set.of());
        assertTrue(
                bedrock.remedies().contains("choose another block"),
                bedrock.remedies().toString());
        assertFalse(bedrock.needsPlayer());
    }

    @Test
    void nullAndEmptyTextAreUnknown() {
        assertEquals(FailureKind.UNKNOWN, advisor.diagnose("x", null, Set.of()).kind());
        assertEquals(FailureKind.UNKNOWN, advisor.diagnose("x", "", Set.of()).kind());
    }

    @Test
    void aBuildRefusalNamesItsCauseAndItsRecovery() {
        Diagnosis own =
                advisor.diagnose("build_structure", "4 65 -7 holds my own minecraft:dirt (attempt 2)", Set.of());
        assertTrue(
                own.remedies().contains("take minecraft:dirt back"),
                own.remedies().toString());
        assertTrue(
                own.remedies().contains("resume the build at its origin"),
                own.remedies().toString());
        assertFalse(own.needsPlayer());

        Diagnosis body = advisor.diagnose("build_structure", "4 65 -7 is where I am standing (attempt 3)", Set.of());
        assertTrue(
                body.remedies().getFirst().contains("step aside"),
                body.remedies().toString());

        Diagnosis mob = advisor.diagnose(
                "build_structure", "4 65 -7 is in the way: minecraft:zombie stands there (attempt 2)", Set.of());
        assertTrue(
                mob.remedies().getFirst().contains("minecraft:zombie"),
                mob.remedies().toString());

        Diagnosis chest = advisor.diagnose(
                "build_structure", "the site isn't clear: minecraft:chest at 4 65 -7 (attempt 0)", Set.of());
        assertTrue(
                chest.remedies().contains("clear minecraft:chest"),
                chest.remedies().toString());
    }

    @Test
    void aSiteHeldByASiblingNamesTheWaitInsteadOfClearingIt() {
        Diagnosis claimed = advisor.diagnose(
                "build_structure", "4 65 -7 is still blocked: another companion is building here", Set.of());
        assertEquals(FailureKind.UNREACHABLE, claimed.kind());
        assertTrue(
                claimed.remedies().getFirst().contains("wait for the other companion"),
                claimed.remedies().toString());
        Diagnosis active = advisor.diagnose(
                "build_structure", "the unfinished build at 4 65 -7 is already being built by Builder", Set.of());
        assertTrue(
                active.remedies().getFirst().toLowerCase(java.util.Locale.ROOT).contains("builder"),
                active.remedies().toString());
    }

    @Test
    void aPlaceTellsABuildToBuildOutsideIt() {
        Diagnosis d = advisor.diagnose("build_structure", "4 65 -7 is inside the house place \"home\" (r=8)", Set.of());
        assertEquals(List.of("build outside home"), d.remedies());
        assertFalse(d.needsPlayer());
    }

    @Test
    void serverProtectionTellsABuildWhereToGoInstead() {
        Diagnosis d = advisor.diagnose(
                "build_structure", "4 65 -7 is protected by the server (spawn protection or a world rule)", Set.of());
        assertEquals(List.of("build outside the server's protected area"), d.remedies());
        assertFalse(d.needsPlayer());
    }

    @Test
    void aBlockedClimbSuggestsAnotherTree() {
        Diagnosis d = advisor.diagnose(
                "fell_tree",
                "there is no clear side to climb the spruce tree at -8 79 42: "
                        + "minecraft:dirt blocks the climb at -7 76 41 in 2 ticks",
                Set.of());

        assertEquals(FailureKind.UNREACHABLE, d.kind());
        assertEquals("no way up the tree", d.detail());
        assertTrue(
                d.remedies().contains("find_trees for another tree"),
                d.remedies().toString());
    }

    @Test
    void diagnosisLineIsReadable() {
        Diagnosis d = advisor.diagnose("build_structure", "missing materials: 3 × minecraft:iron_ingot", Set.of());
        assertEquals(
                "diagnosis: MISSING_ITEM missing 3 minecraft:iron_ingot; try: obtain_item minecraft:iron_ingot",
                d.line());
    }
}
