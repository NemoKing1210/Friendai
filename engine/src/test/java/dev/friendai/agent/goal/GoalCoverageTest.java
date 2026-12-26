package dev.friendai.agent.goal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.friendai.execution.queue.Guard;
import dev.friendai.execution.queue.GuardAction;
import dev.friendai.execution.queue.GuardFacts;
import dev.friendai.execution.queue.PlanDefinition;
import dev.friendai.execution.queue.PlanNode;
import dev.friendai.execution.queue.QueuedStep;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class GoalCoverageTest {
    private static final String PICK = "minecraft:stone_pickaxe";
    private static final String AXE = "minecraft:stone_axe";
    private static final String SHOVEL = "minecraft:stone_shovel";
    private static final String SWORD = "minecraft:stone_sword";

    private static PlanDefinition plan(QueuedStep... steps) {
        return new PlanDefinition(java.util.Arrays.stream(steps)
                .map(step -> (PlanNode) new PlanNode.Action(step))
                .toList());
    }

    private static QueuedStep step(String tool, String json) {
        return new QueuedStep(
                tool,
                com.google.gson.JsonParser.parseString(json).getAsJsonObject(),
                0,
                List.of(),
                null,
                null,
                1,
                List.of());
    }

    private static Criterion criterion(String text, Guard guard) {
        return new Criterion(text, Optional.ofNullable(guard));
    }

    private static QueuedStep buildStep(String... parts) {
        JsonObject args = new JsonObject();
        args.addProperty("generator", "{\"type\":\"house\"}");
        if (parts != null) {
            JsonArray array = new JsonArray();
            for (String part : parts) array.add(part);
            args.add("parts", array);
        }
        return new QueuedStep("build_structure", args, 0, List.of(), null, null, 1, List.of());
    }

    private static PlanNode conditional(PlanNode thenNode, PlanNode elseNode) {
        return new PlanNode.Conditional(
                new Guard.HasItem("minecraft:oak_planks", 1), List.of(thenNode), List.of(elseNode));
    }

    @Test
    void aSplitBuildAcrossConditionalArmsIsRefused() {
        OrderIntent intent = OrderIntent.parse("build a small house with a roof and a door");
        var split = new PlanDefinition(List.of(
                conditional(new PlanNode.Action(buildStep("roof")), new PlanNode.Action(buildStep("entrance")))));

        var result = GoalCoverage.checkPlan(intent, split);

        assertFalse(result.covered(), "one arm builds the roof and the other the door: no path builds both");
        assertTrue(result.describeMissing().contains("roof"), result.describeMissing());
        assertTrue(result.describeMissing().contains("entrance"), result.describeMissing());
    }

    @Test
    void aBuildOnlyOnOneArmOrInsideARepeatIsNotGuaranteed() {
        OrderIntent intent = OrderIntent.parse("build a small house with a roof and a door");
        var buildOrJump = new PlanDefinition(List.of(conditional(
                new PlanNode.Action(buildStep("roof", "entrance")), new PlanNode.Action(step("jump", "{}")))));
        var buildOrJumpResult = GoalCoverage.checkPlan(intent, buildOrJump);
        assertFalse(buildOrJumpResult.covered(), "the else arm jumps without building");
        assertTrue(buildOrJumpResult.describeMissing().contains("no build step"), buildOrJumpResult.describeMissing());

        var repeated = new PlanDefinition(List.of(new PlanNode.Repeat(
                List.of(new PlanNode.Action(buildStep("roof", "entrance"))),
                new Guard.HasItem("minecraft:oak_planks", 4),
                4)));
        var repeatedResult = GoalCoverage.checkPlan(intent, repeated);
        assertFalse(repeatedResult.covered(), "a repeat may exit before its body builds");
        assertTrue(repeatedResult.describeMissing().contains("no build step"), repeatedResult.describeMissing());
    }

    @Test
    void completeAlternativesAndCommonWorkAfterABranchCoverTheBuild() {
        OrderIntent intent = OrderIntent.parse("build a small house with a roof and a door");
        var alternatives = new PlanDefinition(List.of(conditional(
                new PlanNode.Action(buildStep("roof", "entrance")),
                new PlanNode.Action(buildStep("roof", "entrance")))));
        assertTrue(GoalCoverage.checkPlan(intent, alternatives).covered(), "both arms build every part");

        var commonAfter = new PlanDefinition(List.of(
                conditional(new PlanNode.Action(step("jump", "{}")), new PlanNode.Action(step("wait", "{}"))),
                new PlanNode.Action(buildStep("roof", "entrance"))));
        assertTrue(GoalCoverage.checkPlan(intent, commonAfter).covered(), "the common build runs on every path");
    }

    @Test
    void aStageClaimingTheBuildUsesTheSamePathRule() {
        OrderIntent intent = OrderIntent.parse("build a small house with a roof and a door");
        GoalStage buildStage = new GoalStage("build the house", new Guard.BlockAt("minecraft:oak_planks", 0, 64, 0));
        var split = new PlanDefinition(List.of(
                conditional(new PlanNode.Action(buildStep("roof")), new PlanNode.Action(buildStep("entrance")))));
        var complete = new PlanDefinition(List.of(conditional(
                new PlanNode.Action(buildStep("roof", "entrance")),
                new PlanNode.Action(buildStep("roof", "entrance")))));

        assertFalse(
                GoalCoverage.checkPlan(intent, split, buildStage).covered(),
                "a stage claiming the build needs every part on every path");
        assertTrue(GoalCoverage.checkPlan(intent, complete, buildStage).covered(), "both complete arms pass");
    }

    @Test
    void oneToolCannotCoverAFourToolOrderEvenWhenTheModelSaysSo() {
        OrderIntent intent = OrderIntent.parse("make one stone tool set for each of us");
        List<Criterion> narrow = List.of(criterion("one pickaxe", new Guard.HandedOver(PICK, 1, 10)));

        var result = GoalCoverage.checkProof(intent, narrow);

        assertFalse(result.covered());
        assertEquals(4, result.missing().size(), result.describeMissing());
    }

    @Test
    void aPlanWithOneDeliveryDoesNotCoverAFourToolOrder() {
        OrderIntent intent = OrderIntent.parse("make one stone tool set for each of us");
        var plan = plan(step("give_items", "{\"item\":\"" + PICK + "\",\"count\":1,\"retain\":1,\"strict\":true}"));

        var result = GoalCoverage.checkPlan(intent, plan);

        assertFalse(result.covered());
        assertEquals(3, result.missing().size(), result.describeMissing());
    }

    @Test
    void fourStrictTransfersCoverTheKitAndKeepTheRetainedShare() {
        OrderIntent intent = OrderIntent.parse("make one stone tool set for each of us");
        QueuedStep[] steps = List.of(PICK, AXE, SHOVEL, SWORD).stream()
                .map(item -> step("give_items", "{\"item\":\"" + item + "\",\"count\":1,\"retain\":1,\"strict\":true}"))
                .toArray(QueuedStep[]::new);

        var result = GoalCoverage.checkPlan(intent, plan(steps));

        assertTrue(result.covered(), result.describeMissing());
    }

    @Test
    void aPartialDeliveryIsNarrowerThanTheRequestedCount() {
        OrderIntent intent = OrderIntent.parse("give me 8 bread");
        var plan = plan(step("give_items", "{\"item\":\"minecraft:bread\",\"count\":4}"));

        var result = GoalCoverage.checkPlan(intent, plan);

        assertFalse(result.covered());
        assertTrue(result.describeMissing().contains("owner 8"), result.describeMissing());
    }

    @Test
    void aBuildMissingARequestedPartIsRefused() {
        OrderIntent intent = OrderIntent.parse("build a small house with a roof and a door");
        JsonArray parts = new JsonArray();
        parts.add("floor");
        parts.add("walls");
        JsonObject args = new JsonObject();
        args.add("parts", parts);
        args.addProperty("generator", "{\"type\":\"house\"}");
        var plan = plan(new QueuedStep("build_structure", args, 0, List.of(), null, null, 1, List.of()));

        var result = GoalCoverage.checkPlan(intent, plan);

        assertFalse(result.covered());
        assertTrue(result.describeMissing().contains("roof"), result.describeMissing());
    }

    @Test
    void aPlainBuildStillNeedsABuildStep() {
        // "build a house" names no parts, which used to skip the whole build check.
        OrderIntent intent = OrderIntent.parse("build a house");
        assertFalse(intent.builds().isEmpty(), "the order names a structure");

        assertFalse(GoalCoverage.checkPlan(intent, plan(step("jump", "{}"))).covered(), "no build step, no build");
        var withBuild = plan(new QueuedStep(
                "build_structure",
                com.google.gson.JsonParser.parseString("{\"generator\":\"{\\\"type\\\":\\\"house\\\"}\"}")
                        .getAsJsonObject(),
                0,
                List.of(),
                null,
                null,
                1,
                List.of()));
        assertTrue(GoalCoverage.checkPlan(intent, withBuild).covered(), "the build step makes it");
    }

    /** A goal with only a block_at criterion yields an unnamed build need; a bounded craft stage is still admitted. */
    @Test
    void aStagedCraftPlanIsAdmittedForABuildGoal() {
        OrderIntent intent = OrderIntent.fromCriteria(
                "Построить простой деревянный домик с сундуками и печкой",
                List.of(criterion("a plank at the home", new Guard.BlockAt("minecraft:oak_planks", -20, 86, -8))));
        assertEquals(1, intent.builds().size());
        assertEquals("", intent.builds().getFirst().structure());

        GoalStage stage = new GoalStage("craft a chest", new Guard.HasItem("minecraft:chest", 1));
        var craft = plan(step("craft_item", "{\"item\":\"minecraft:chest\",\"count\":1}"));

        assertTrue(GoalCoverage.checkPlan(intent, craft, stage).covered(), "the craft stage is admitted");
    }

    /** A stage whose done_when claims the build still requires the build step; the named stage check changes nothing. */
    @Test
    void aBuildStageWithoutABuildStepIsRefused() {
        OrderIntent intent = OrderIntent.fromCriteria(
                "Построить простой деревянный домик",
                List.of(criterion("a plank at the home", new Guard.BlockAt("minecraft:oak_planks", -20, 86, -8))));
        GoalStage buildStage = new GoalStage("build the house", new Guard.BlockAt("minecraft:oak_planks", -20, 86, -8));
        var craft = plan(step("craft_item", "{\"item\":\"minecraft:chest\",\"count\":1}"));

        var refused = GoalCoverage.checkPlan(intent, craft, buildStage);
        assertFalse(refused.covered(), "a build stage without build_structure must be refused");
        assertTrue(refused.describeMissing().contains("the building"), refused.describeMissing());
        assertTrue(refused.describeMissing().contains("build"), refused.describeMissing());
        assertFalse(refused.describeMissing().startsWith(" "), refused.describeMissing());

        var build = plan(step("build_structure", "{\"generator\":\"{\\\"type\\\":\\\"house\\\"}\"}"));
        assertTrue(GoalCoverage.checkPlan(intent, build, buildStage).covered(), "the build step answers the stage");
    }

    /** Without a declared stage the full order still demands the build step, and an unnamed build is named. */
    @Test
    void aNonStagedPlanWithoutTheBuildStepIsRefused() {
        OrderIntent intent = OrderIntent.fromCriteria(
                "Построить простой деревянный домик",
                List.of(criterion("a plank at the home", new Guard.BlockAt("minecraft:oak_planks", -20, 86, -8))));
        var craft = plan(step("craft_item", "{\"item\":\"minecraft:chest\",\"count\":1}"));

        var refused = GoalCoverage.checkPlan(intent, craft);
        assertFalse(refused.covered(), "a non-staged plan still needs the build step");
        assertTrue(refused.describeMissing().contains("the building"), refused.describeMissing());
        assertTrue(refused.describeMissing().contains("build"), refused.describeMissing());
        assertFalse(refused.describeMissing().startsWith(" "), refused.describeMissing());

        var build = plan(step("build_structure", "{\"generator\":\"{\\\"type\\\":\\\"house\\\"}\"}"));
        assertTrue(GoalCoverage.checkPlan(intent, build).covered(), "the build step answers the order");
    }

    /** A stage that claims an owner delivery requires that delivery; a stage fact with no plan step is admitted. */
    @Test
    void aStageClaimsOnlyItsOwnDoneWhen() {
        OrderIntent order = OrderIntent.parse("give me 2 bread and 4 oak logs");
        GoalStage deliverBread = new GoalStage("hand over the bread", new Guard.HandedOver("minecraft:bread", 2, 10));
        var breadOnly = plan(step("give_items", "{\"item\":\"minecraft:bread\",\"count\":2,\"retain\":0}"));
        var logsOnly = plan(step("give_items", "{\"item\":\"minecraft:oak_log\",\"count\":4}"));

        assertTrue(GoalCoverage.checkPlan(order, breadOnly, deliverBread).covered(), "the stage delivery answers it");
        var refused = GoalCoverage.checkPlan(order, logsOnly, deliverBread);
        assertFalse(refused.covered(), "the bread delivery is the declared stage's claim");
        assertTrue(refused.describeMissing().contains("minecraft:bread"), refused.describeMissing());

        GoalStage reachNether = new GoalStage("reach the overworld", new Guard.InDimension("minecraft:overworld"));
        assertTrue(
                GoalCoverage.checkPlan(order, logsOnly, reachNether).covered(),
                "a live fact with no plan-step requirement needs no plan step");
    }

    /** A completion claim needs a block at the place the plan builds, not at any block that happens to hold. */
    @Test
    void aBuildIsProvedAtItsOwnSite() {
        OrderIntent order = OrderIntent.parse("build a house")
                .withBuildSites(List.of(new OrderIntent.BuildNeed("house", java.util.Set.of(), 10, 64, -3)));
        Criterion elsewhere = criterion("an old wall", new Guard.BlockAt("minecraft:oak_planks", 1, 64, 1));
        Criterion atSite =
                criterion("a plank at the build's origin", new Guard.BlockAt("minecraft:oak_planks", 10, 64, -3));

        var wrongPlace = GoalCoverage.checkProof(order, List.of(elsewhere));
        var rightPlace = GoalCoverage.checkProof(order, List.of(atSite));

        assertFalse(wrongPlace.covered(), "a pre-existing block elsewhere is not the structure");
        assertTrue(wrongPlace.describeMissing().contains("checks the build site"), wrongPlace.describeMissing());
        assertTrue(rightPlace.covered(), rightPlace.describeMissing());
    }

    /** The same place in another dimension is a different place: a criterion there cannot prove this build. */
    @Test
    void aBuildSiteNamesItsWorld() {
        OrderIntent order = OrderIntent.parse("build a house")
                .withBuildSites(List.of(
                        new OrderIntent.BuildNeed("house", java.util.Set.of(), 10, 64, -3, "minecraft:overworld")));
        Criterion elsewhere = criterion(
                "a plank in the nether", new Guard.BlockAt("minecraft:oak_planks", 10, 64, -3, "minecraft:the_nether"));
        Criterion atSite = criterion(
                "a plank at the build's origin",
                new Guard.BlockAt("minecraft:oak_planks", 10, 64, -3, "minecraft:overworld"));
        Criterion unbounded =
                criterion("a plank at the same coordinates", new Guard.BlockAt("minecraft:oak_planks", 10, 64, -3));

        var wrongWorld = GoalCoverage.checkProof(order, List.of(elsewhere));
        assertFalse(wrongWorld.covered(), "matching XYZ in another dimension is not the structure");
        assertTrue(wrongWorld.describeMissing().contains("checks the build site"), wrongWorld.describeMissing());
        assertFalse(
                GoalCoverage.checkProof(order, List.of(unbounded)).covered(),
                "a position with no world says nothing about a site that names one");
        assertTrue(
                GoalCoverage.checkProof(order, List.of(atSite)).covered(),
                "the same coordinates in the site's own world prove it");
    }

    /**
     * A build step that names no world builds where the companion stands, so the site is bound to that world; a step
     * that names one keeps it, and the older unbound entry point stays unbound.
     */
    @Test
    void aBuildStepWithNoWorldTakesTheCompanionsWorld() {
        PlanDefinition build = plan(
                step("build_structure", "{\"generator\":\"{\\\"type\\\":\\\"house\\\"}\",\"x\":5,\"y\":6,\"z\":7}"));
        PlanDefinition elsewhere =
                plan(step("build_structure", "{\"x\":5,\"y\":6,\"z\":7,\"dimension\":\"minecraft:the_nether\"}"));

        var filled = GoalCoverage.sitesInWorld(build, "minecraft:overworld");
        assertEquals("minecraft:overworld", filled.getFirst().dimension());
        assertTrue(filled.getFirst().bindsDimension(), "the site is proved in the companion's world");
        assertEquals(5, filled.getFirst().x(), "the coordinates the step already named are untouched");

        assertEquals(
                "minecraft:the_nether",
                GoalCoverage.sitesInWorld(elsewhere, "minecraft:overworld")
                        .getFirst()
                        .dimension(),
                "a step that names its world keeps it");
        assertFalse(
                GoalCoverage.sitesOf(build).getFirst().bindsDimension(),
                "the plain entry point still reads a step with no world as unbound");
        assertFalse(
                GoalCoverage.sitesInWorld(build, "").getFirst().bindsDimension(),
                "an unknown companion world leaves the site unbound rather than inventing one");
    }

    @Test
    void anExplicitCoordinateBuildInTheCompanionsWorldMatchesTheBoundSite() {
        PlanDefinition build = plan(
                step("build_structure", "{\"generator\":\"{\\\"type\\\":\\\"house\\\"}\",\"x\":10,\"y\":64,\"z\":-3}"));
        OrderIntent order = OrderIntent.parse("build a house")
                .withBuildSites(GoalCoverage.sitesInWorld(build, "minecraft:overworld"));

        assertTrue(order.builds().getFirst().bindsDimension(), "the order site is bound to the companion's world");
        var accepted = GoalCoverage.checkPlan(order, build);
        assertTrue(
                accepted.covered(),
                "an explicit-coordinate build step matches its bound world: " + accepted.describeMissing());

        PlanDefinition otherWorld = plan(step(
                "build_structure",
                "{\"generator\":\"{\\\"type\\\":\\\"house\\\"}\",\"x\":10,\"y\":64,\"z\":-3,"
                        + "\"dimension\":\"minecraft:the_nether\"}"));
        var refused = GoalCoverage.checkPlan(order, otherWorld);
        assertFalse(refused.covered(), "a step explicitly bound to another dimension cannot answer this site");
    }

    /** A generator step names no structure, so the one build an order names takes the one site the plan has. */
    @Test
    void anUnnamedBuildStepPlacesTheOrdersOneStructure() {
        OrderIntent placed = OrderIntent.parse("build a house")
                .withBuildSites(List.of(new OrderIntent.BuildNeed("", java.util.Set.of(), 5, 6, 7)));

        assertTrue(placed.builds().getFirst().hasSite(), placed.builds().toString());
        assertEquals(5, placed.builds().getFirst().x());
        assertEquals(6, placed.builds().getFirst().y());
        assertEquals(7, placed.builds().getFirst().z());
    }

    /** An order with no site yet keeps the older rule: a block criterion is required, its place is not compared. */
    @Test
    void anOrderWithoutASiteStillNeedsABlockCriterion() {
        OrderIntent intent = OrderIntent.parse("build a house");
        Criterion block = criterion("a plank", new Guard.BlockAt("minecraft:oak_planks", 1, 64, 1));

        assertTrue(GoalCoverage.checkProof(intent, List.of(block)).covered());
        assertFalse(GoalCoverage.checkProof(intent, List.of()).covered(), "no block criterion proves nothing");
    }

    @Test
    void aPossessionQuestionNeedsOnlyTheOwnerInventoryCriterion() {
        OrderIntent intent = OrderIntent.parse("do I have 3 diamonds?");
        var result = GoalCoverage.checkProof(
                intent, List.of(criterion("owner holds diamonds", new Guard.Possesses("minecraft:diamond", 3))));

        assertTrue(result.covered(), result.describeMissing());
    }

    /** A queued step is intent, not evidence: only a hand-over or pickup can complete an order. */
    @Test
    void aQueuedDeliveryStepDoesNotProveTheOwnerReceivedIt() {
        OrderIntent intent = OrderIntent.parse("give me 8 bread");
        var plan = plan(step("give_items", "{\"item\":\"minecraft:bread\",\"count\":8}"));

        assertTrue(GoalCoverage.checkPlan(intent, plan).covered(), "the plan admits the full quantity");
        assertFalse(
                GoalCoverage.checkProof(intent, List.of()).covered(),
                "until the hand-over is recorded the order is not proved");
    }

    /** Existing stock answers "do I have", never "bring me": the two orders read different guards. */
    @Test
    void aPossessionGuardCannotCompleteADeliveryOrder() {
        OrderIntent intent = OrderIntent.parse("bring me 2 diamonds");
        Criterion existingStock = criterion("owner has diamonds", new Guard.Possesses("minecraft:diamond", 2));

        var result = GoalCoverage.checkProof(intent, List.of(existingStock));

        assertFalse(result.covered(), result.describeMissing());
        assertTrue(result.describeMissing().contains("no proven delivery"), result.describeMissing());
    }

    /** A build order closes on a block the world can inspect, not on the model's report. */
    @Test
    void aBuildOrderNeedsABlockCriterionAtCompletion() {
        OrderIntent intent = OrderIntent.parse("build a small house with a roof and a door");
        Criterion narrative = criterion("the house looks right", null);
        Criterion block = criterion("a plank at the origin", new Guard.BlockAt("minecraft:oak_planks", 1, 64, 1));

        var withoutBlocks = GoalCoverage.checkProof(intent, List.of(narrative));
        var withBlocks = GoalCoverage.checkProof(intent, List.of(block));

        assertFalse(withoutBlocks.covered(), "a free-form criterion proves no structure");
        assertTrue(withoutBlocks.describeMissing().contains("no block criterion"), withoutBlocks.describeMissing());
        assertTrue(withBlocks.covered(), withBlocks.describeMissing());
    }

    /** Any step that makes the item exist counts, not only {@code obtain_*}: mining is how stone arrives. */
    @Test
    void aMiningStepCoversAnOrderForItsDrop() {
        OrderIntent intent = OrderIntent.parse("give me 4 cobblestone");
        var plan = plan(
                step("mine_blocks", "{\"block\":\"minecraft:cobblestone\",\"count\":4}"),
                step("give_items", "{\"item\":\"minecraft:cobblestone\",\"count\":4}"));

        assertTrue(GoalCoverage.checkPlan(intent, plan).covered(), "mining four covers four given");
    }

    @Test
    void aCraftingStepCoversAnOrderForItsResult() {
        OrderIntent intent = OrderIntent.parse("give me 1 minecraft:crafting_table");
        var plan = plan(step("craft_item", "{\"item\":\"minecraft:crafting_table\",\"count\":1}"));

        assertFalse(GoalCoverage.checkPlan(intent, plan).covered(), "crafting the item is not handing it over");

        var withDelivery = plan(
                step("craft_item", "{\"item\":\"minecraft:crafting_table\",\"count\":1}"),
                step("give_items", "{\"item\":\"minecraft:crafting_table\",\"count\":1}"));
        assertTrue(GoalCoverage.checkPlan(intent, withDelivery).covered(), "craft then give covers the order");
    }

    @Test
    void aPlanThatProducesNothingStillFailsTheDelivery() {
        OrderIntent intent = OrderIntent.parse("give me 4 cobblestone");
        var plan = plan(step("jump", "{}"));

        assertFalse(GoalCoverage.checkPlan(intent, plan).covered());
    }

    /**
     * A companion-only share ("get stone") is what the companion should end up holding, proved by the goal's own
     * criterion; a plan that does not mine it is not refused, because the work asked for may start elsewhere.
     */
    @Test
    void aCompanionOnlyShareIsNotAnAdmissionRequirement() {
        OrderIntent intent = OrderIntent.parse("mine 4 stone");
        var plan = plan(step("jump", "{}"));

        assertTrue(GoalCoverage.checkPlan(intent, plan).covered());
        assertFalse(GoalCoverage.checkProof(intent, List.of()).covered(), "the stock is still owed at completion");
    }

    /** A conditional on the ordered item decides which delivery happens: each arm is a path of its own. */
    @Test
    void twoExclusiveBranchesDeliveringOneEachDoNotCoverAnOrderForTwo() {
        OrderIntent intent = OrderIntent.parse("give me 2 bread");
        var plan = new PlanDefinition(List.of(new PlanNode.Conditional(
                new Guard.HasItem("minecraft:bread", 2),
                List.of(new PlanNode.Action(step("give_items", "{\"item\":\"minecraft:bread\",\"count\":1}"))),
                List.of(new PlanNode.Action(step("give_items", "{\"item\":\"minecraft:bread\",\"count\":1}"))))));

        var result = GoalCoverage.checkPlan(intent, plan);

        assertFalse(result.covered(), "each successful path delivers only one");
        assertTrue(result.describeMissing().contains("owner 2"), result.describeMissing());
    }

    @Test
    void aBranchWhoseArmDeliversNothingDoesNotCoverTheOrder() {
        OrderIntent intent = OrderIntent.parse("give me 2 bread");
        var plan = new PlanDefinition(List.of(new PlanNode.Conditional(
                new Guard.HasItem("minecraft:bread", 2),
                List.of(new PlanNode.Action(step("give_items", "{\"item\":\"minecraft:bread\",\"count\":2}"))),
                List.of(new PlanNode.Action(step("jump", "{}"))))));

        assertFalse(
                GoalCoverage.checkPlan(intent, plan).covered(),
                "reaching the other arm is a successful run that delivers nothing");
    }

    @Test
    void workAfterAConditionalBelongsToEveryPath() {
        OrderIntent intent = OrderIntent.parse("give me 2 bread");
        var plan = new PlanDefinition(List.of(
                new PlanNode.Conditional(
                        new Guard.HasItem("minecraft:bread", 2),
                        List.of(new PlanNode.Action(step("give_items", "{\"item\":\"minecraft:bread\",\"count\":1}"))),
                        List.of(new PlanNode.Action(step("give_items", "{\"item\":\"minecraft:bread\",\"count\":1}")))),
                new PlanNode.Action(step("give_items", "{\"item\":\"minecraft:bread\",\"count\":1}"))));

        assertTrue(
                GoalCoverage.checkPlan(intent, plan).covered(),
                "one given in either arm plus one after covers the order on both paths");
    }

    @Test
    void aRepeatBodyIsCreditedOnceBecauseItMayRunOnce() {
        OrderIntent intent = OrderIntent.parse("give me 2 bread");
        var plan = new PlanDefinition(List.of(new PlanNode.Repeat(
                List.of(new PlanNode.Action(step("give_items", "{\"item\":\"minecraft:bread\",\"count\":2}"))),
                new Guard.HasItem("minecraft:bread", 9),
                8)));

        assertFalse(
                GoalCoverage.checkPlan(intent, plan).covered(),
                "a repeat that ends on its condition may never hand anything over");
    }

    @Test
    void handoverRetainFloorsDoNotStack() {
        // One given and two kept: two hand-overs that each keep one promise one kept item, never two.
        OrderIntent intent = OrderIntent.parse("give me 3 bread and keep 2");
        var plan = plan(
                step("give_items", "{\"item\":\"minecraft:bread\",\"count\":2,\"retain\":1}"),
                step("give_items", "{\"item\":\"minecraft:bread\",\"count\":2,\"retain\":1}"));

        assertFalse(GoalCoverage.checkPlan(intent, plan).covered(), "two floors of one keep one");
        assertTrue(
                GoalCoverage.checkPlan(intent, plan).describeMissing().contains("retained share"),
                GoalCoverage.checkPlan(intent, plan).describeMissing());
    }

    // ---- retained stock at the end of each executable path (TODO 242) ----

    /**
     * A plan that gathers three and hands over two keeps one: the surplus is carried through the hand-over instead
     * of being cancelled by the producer's own requested count.
     */
    @Test
    void surplusAfterAHandOverCountsTowardsTheRetainedShare() {
        OrderIntent keepOne = OrderIntent.parse("give me 3 bread and keep 1");
        var gatherThree = plan(
                step("obtain_item", "{\"item\":\"minecraft:bread\",\"count\":3}"),
                step("give_items", "{\"item\":\"minecraft:bread\",\"count\":2,\"strict\":true}"));
        assertTrue(
                GoalCoverage.checkPlan(keepOne, gatherThree).covered(),
                GoalCoverage.checkPlan(keepOne, gatherThree).describeMissing());

        OrderIntent keepTwo = OrderIntent.parse("give me 3 bread and keep 2");
        assertFalse(
                GoalCoverage.checkPlan(keepTwo, gatherThree).covered(),
                "one gathered item is left after the hand-over, not two");
    }

    /**
     * A conditional runs one arm. A plan whose other arm keeps the required stock is not a promise: a successful run
     * may take the arm that keeps nothing, so admission must read the poorer path's stock, not the best floor named
     * anywhere in the tree.
     */
    @Test
    void aSuccessfulArmThatKeepsTooFewItemsIsRefused() {
        OrderIntent keepOne = OrderIntent.parse("give me 3 bread and keep 1");
        var plan = new PlanDefinition(List.of(new PlanNode.Conditional(
                new Guard.HasItem("minecraft:bread", 3),
                List.of(
                        new PlanNode.Action(step("obtain_item", "{\"item\":\"minecraft:bread\",\"count\":3}")),
                        new PlanNode.Action(step(
                                "give_items",
                                "{\"item\":\"minecraft:bread\",\"count\":2,\"retain\":1,\"strict\":true}"))),
                List.of(
                        new PlanNode.Action(step("obtain_item", "{\"item\":\"minecraft:bread\",\"count\":3}")),
                        new PlanNode.Action(
                                step("give_items", "{\"item\":\"minecraft:bread\",\"count\":3,\"strict\":true}"))))));

        var result = GoalCoverage.checkPlan(keepOne, plan);

        assertFalse(result.covered(), "the arm that hands all three over keeps nothing");
        assertTrue(result.describeMissing().contains("retained share"), result.describeMissing());
    }

    // ---- the residual order of a partially met request (TODO 240) ----

    /**
     * A recovery plan answers what is still owed. With bread already proved handed over, the residual is the logs,
     * and a plan that delivers exactly those is admitted; the same plan is refused against the whole order.
     */
    @Test
    void aProvenDeliveryShrinksTheOrderToTheRemainingItem() {
        OrderIntent order = OrderIntent.parse("give me 2 bread and 4 oak logs");
        List<Criterion> criteria =
                List.of(criterion("two loaves handed over", new Guard.HandedOver("minecraft:bread", 2, 10)));
        var plan = plan(step("give_items", "{\"item\":\"minecraft:oak_log\",\"count\":4}"));

        assertFalse(GoalCoverage.checkPlan(order, plan).covered(), "the whole order still owes its bread and logs");
        OrderIntent residual = GoalCoverage.residual(order, criteria);
        assertEquals(1, residual.items().size(), residual.items().toString());
        assertEquals("minecraft:oak_log", residual.items().getFirst().item());
        assertTrue(
                GoalCoverage.checkPlan(residual, plan).covered(),
                GoalCoverage.checkPlan(residual, plan).describeMissing());
    }

    @Test
    void aTranslatedOrderIsMeasuredFromItsTypedModelCriteria() {
        List<Criterion> criteria =
                List.of(criterion("twelve bread handed over", new Guard.HandedOver("minecraft:bread", 12, 10)));
        OrderIntent intent = OrderIntent.fromCriteria("Принеси мне 12 хлеба", criteria);

        assertTrue(intent.recognised(), "the typed criteria make the translated order measurable");
        assertEquals(1, intent.items().size());
        assertEquals("minecraft:bread", intent.items().getFirst().item());
        assertEquals(12, intent.items().getFirst().ownerCount());
        assertFalse(
                GoalCoverage.checkPlan(intent, plan(step("give_items", "{\"item\":\"minecraft:bread\",\"count\":8}")))
                        .covered(),
                "the wrong quantity is still rejected");
        assertFalse(
                GoalCoverage.checkPlan(
                                intent, plan(step("give_items", "{\"item\":\"minecraft:oak_log\",\"count\":12}")))
                        .covered(),
                "the wrong item is still rejected");
        assertTrue(
                GoalCoverage.checkPlan(intent, plan(step("give_items", "{\"item\":\"minecraft:bread\",\"count\":12}")))
                        .covered(),
                "the covering delivery is admitted");
    }

    @Test
    void aTypedGoalIntentUsesCriteriaForABuildSiteAndDimension() {
        List<Criterion> criteria = List.of(criterion(
                "a stone floor at the site", new Guard.BlockAt("minecraft:stone", 10, 64, -3, "minecraft:overworld")));
        Goal goal = new Goal(
                1,
                "Построй площадку",
                criteria,
                GoalStatus.ACTIVE,
                0,
                0,
                List.of(),
                0,
                false,
                0L,
                "Построй площадку из камня там, где я стою",
                null,
                null,
                null);

        OrderIntent intent = goal.intent();

        assertTrue(intent.recognised());
        assertEquals(1, intent.builds().size());
        assertEquals("minecraft:overworld", intent.builds().getFirst().dimension());
        assertTrue(intent.builds().getFirst().hasSite());
        assertTrue(GoalCoverage.checkProof(intent, criteria).covered(), "the typed site criterion proves the build");
    }

    /** A partial hand-over shrinks the outstanding count without repeating what the owner already accepted. */
    @Test
    void anAcceptedPartialHandOverShrinksTheOutstandingCount() {
        OrderIntent order = OrderIntent.parse("give me 12 bread");
        List<Criterion> criteria =
                List.of(criterion("twelve handed over", new Guard.HandedOver("minecraft:bread", 12, 10)));
        GuardFacts facts = new GuardFacts() {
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
            public int handedOverItems(String idOrTag, long afterTick) {
                return idOrTag.equals("minecraft:bread") ? 4 : 0;
            }
        };

        OrderIntent residual = GoalCoverage.residual(order, criteria, facts);

        assertEquals(8, residual.items().getFirst().ownerCount());
        assertFalse(
                GoalCoverage.checkPlan(residual, plan(step("give_items", "{\"item\":\"minecraft:bread\",\"count\":4}")))
                        .covered(),
                "the accepted four are not demanded again");
        assertTrue(
                GoalCoverage.checkPlan(residual, plan(step("give_items", "{\"item\":\"minecraft:bread\",\"count\":8}")))
                        .covered());
    }

    /** A different wood does not inherit the accepted delivery of the old one. */
    @Test
    void aReplacementMaterialGetsNoCreditFromAnotherItemsDelivery() {
        OrderIntent order = OrderIntent.parse("give me 4 spruce logs");
        List<Criterion> criteria =
                List.of(criterion("four oak handed over", new Guard.HandedOver("minecraft:oak_log", 4, 10)));
        GuardFacts facts = new GuardFacts() {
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
            public int handedOverItems(String idOrTag, long afterTick) {
                return idOrTag.equals("minecraft:oak_log") ? 4 : 0;
            }
        };

        OrderIntent residual = GoalCoverage.residual(order, criteria, facts);
        assertEquals("minecraft:spruce_log", residual.items().getFirst().item());
        assertEquals(4, residual.items().getFirst().ownerCount());
    }

    /** A partial residual is still refused: proving one loaf does not cover an order for two. */
    @Test
    void aPartialResidualStillRejectsAnIncompletePlan() {
        OrderIntent order = OrderIntent.parse("give me 5 bread");
        List<Criterion> criteria =
                List.of(criterion("two loaves handed over", new Guard.HandedOver("minecraft:bread", 2, 10)));
        OrderIntent residual = GoalCoverage.residual(order, criteria);

        assertEquals(3, residual.items().getFirst().ownerCount());
        assertFalse(
                GoalCoverage.checkPlan(residual, plan(step("give_items", "{\"item\":\"minecraft:bread\",\"count\":2}")))
                        .covered());
        assertTrue(
                GoalCoverage.checkPlan(residual, plan(step("give_items", "{\"item\":\"minecraft:bread\",\"count\":3}")))
                        .covered());
    }

    /** Stock the owner already held is not a delivery, so it never shrinks the residual. */
    @Test
    void existingStockIsNotAResidualDelivery() {
        OrderIntent order = OrderIntent.parse("give me 2 bread");
        List<Criterion> criteria =
                List.of(criterion("owner holds two loaves", new Guard.Possesses("minecraft:bread", 2)));

        assertEquals(
                2, GoalCoverage.residual(order, criteria).items().getFirst().ownerCount());
    }

    /** What remains is one item with no delivery left: nothing to admit, and the order reads as fully answered. */
    @Test
    void anAnsweredOrderLeavesNoResidualWork() {
        OrderIntent order = OrderIntent.parse("give me 2 bread");
        List<Criterion> criteria =
                List.of(criterion("two loaves handed over", new Guard.HandedOver("minecraft:bread", 2, 10)));
        OrderIntent residual = GoalCoverage.residual(order, criteria);

        assertTrue(residual.items().isEmpty());
        assertTrue(residual.builds().isEmpty());
        assertFalse(residual.recognised(), "nothing measurable is left to plan");
    }

    /**
     * A criterion declares what the goal will prove, not what it has proved: the oak-log guard is unmet, so the
     * residual keeps the logs and shrinks only the bread. Reading a declared count as evidence would empty the order
     * and then admit a plan for work that is not done.
     */
    @Test
    void anUnmetCriterionDoesNotShrinkTheOrder() {
        OrderIntent order = OrderIntent.parse("give me 2 bread and 4 oak logs");
        List<Criterion> criteria = List.of(
                criterion("two loaves handed over", new Guard.HandedOver("minecraft:bread", 2, 10)),
                criterion("four logs handed over", new Guard.HandedOver("minecraft:oak_log", 4, 10)));
        GuardFacts facts = new GuardFacts() {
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
            public int handedOverItems(String idOrTag, long afterTick) {
                return idOrTag.equals("minecraft:bread") ? 2 : 0;
            }
        };

        List<Criterion> proven = GoalCoverage.proven(criteria, facts);

        assertEquals(1, proven.size(), proven.toString());
        OrderIntent residual = GoalCoverage.residual(order, proven);
        assertEquals(1, residual.items().size(), residual.items().toString());
        assertEquals("minecraft:oak_log", residual.items().getFirst().item());
        assertEquals(4, residual.items().getFirst().ownerCount());
    }

    /** A build the order names survives a proven item delivery: the residual still needs its build step. */
    @Test
    void aBuildStaysInTheResidualAfterADeliveryIsProven() {
        OrderIntent order = OrderIntent.parse("build a house and give me 2 bread");
        List<Criterion> criteria =
                List.of(criterion("two loaves handed over", new Guard.HandedOver("minecraft:bread", 2, 10)));

        OrderIntent residual = GoalCoverage.residual(order, criteria);

        assertTrue(residual.items().isEmpty(), "the bread is answered");
        assertEquals(1, residual.builds().size(), "the house is still owed");
        assertFalse(
                GoalCoverage.checkPlan(residual, plan(step("jump", "{}"))).covered(),
                "a plan without the build step does not answer the residual");
    }

    /**
     * A resource the owner only asked to mine is not a delivery. The plan that gathers the stone and hands over the
     * bread is complete; a plan that gathers the stone alone is not.
     */
    @Test
    void anOrderToMineAndToDeliverDoesNotDemandADeliveryOfTheMinedItem() {
        OrderIntent order = OrderIntent.parse("give me 2 bread and mine 4 stone");
        var complete = plan(
                step("mine_blocks", "{\"block\":\"minecraft:stone\",\"count\":4}"),
                step("give_items", "{\"item\":\"minecraft:bread\",\"count\":2}"));

        assertTrue(GoalCoverage.checkPlan(order, complete).covered(), "the order was answered in full");
        var gatheringOnly = plan(step("mine_blocks", "{\"block\":\"minecraft:stone\",\"count\":4}"));
        assertFalse(GoalCoverage.checkPlan(order, gatheringOnly).covered(), "the bread is still owed");
    }

    @Test
    void aCompositeDeliveryCriterionProvesItsItem() {
        OrderIntent intent = OrderIntent.parse("give me 8 bread");
        Criterion composite = criterion(
                "all of the delivery",
                new Guard.AllOf(List.of(
                        new Guard.HandedOver("minecraft:bread", 8, 0), new Guard.InDimension("minecraft:overworld"))));

        var result = GoalCoverage.checkProof(intent, List.of(composite));

        assertTrue(result.covered(), result.describeMissing());
    }

    @Test
    void aCompositeWithOneMissingLeafDoesNotProve() {
        OrderIntent intent = OrderIntent.parse("give me 8 bread");
        Criterion composite = criterion(
                "only two delivered",
                new Guard.AllOf(List.of(
                        new Guard.HandedOver("minecraft:iron_ingot", 2, 0),
                        new Guard.InDimension("minecraft:overworld"))));

        assertFalse(GoalCoverage.checkProof(intent, List.of(composite)).covered());
    }

    @Test
    void anAnyOfProvesWhenOneArmDoes() {
        OrderIntent intent = OrderIntent.parse("give me 8 bread");
        Criterion composite = criterion(
                "either a handover or a pickup",
                new Guard.AnyOf(List.of(
                        new Guard.HandedOver("minecraft:bread", 8, 0), new Guard.PickedUp("minecraft:bread", 8, 0))));

        assertTrue(GoalCoverage.checkProof(intent, List.of(composite)).covered());
    }

    @Test
    void anAnyOfCannotCombineADeliveryArmWithAStockArm() {
        OrderIntent intent = OrderIntent.parse("give me 5 bread and keep 2");
        Criterion composite = criterion(
                "either a handover or a stock",
                new Guard.AnyOf(List.of(
                        new Guard.HandedOver("minecraft:bread", 5, 0), new Guard.HasItem("minecraft:bread", 2))));

        assertFalse(
                GoalCoverage.checkProof(intent, List.of(composite)).covered(),
                "one arm cannot prove the delivery while another proves the retained share");
    }

    @Test
    void anInlineBlueprintBindsItsSingleBuildSite() {
        JsonObject args = com.google.gson.JsonParser.parseString(
                        "{\"blueprint\":\"{\\\"size\\\":[1,1,1],\\\"blocks\\\":[]}\",\"x\":10,\"y\":64,\"z\":-3}")
                .getAsJsonObject();
        QueuedStep build =
                new QueuedStep("build_structure", args, null, List.of(), GuardAction.WAIT, null, 1, List.of());
        OrderIntent order = OrderIntent.parse("build a house").withBuildSites(GoalCoverage.sitesOf(plan(build)));
        Criterion here = criterion("walls here", new Guard.BlockAt("minecraft:oak_planks", 10, 64, -3));
        Criterion elsewhere = criterion("walls elsewhere", new Guard.BlockAt("minecraft:oak_planks", 0, 64, 0));

        assertTrue(GoalCoverage.checkProof(order, List.of(here)).covered());
        assertFalse(
                GoalCoverage.checkProof(order, List.of(elsewhere)).covered(),
                "a block anywhere must not prove an unnamed inline build");
    }

    @Test
    void aNestedNotNeverProvesADelivery() {
        OrderIntent intent = OrderIntent.parse("give me 8 bread");
        Criterion negated =
                criterion("not an empty hand", new Guard.Not(new Guard.HandedOver("minecraft:bread", 8, 0)));

        assertFalse(
                GoalCoverage.checkProof(intent, List.of(negated)).covered(),
                "a negation cannot prove a positive delivery");
    }

    @Test
    void aCompositeBuildCriterionProvesTheStructureAtItsSite() {
        OrderIntent order = OrderIntent.parse("build a house")
                .withBuildSites(List.of(new OrderIntent.BuildNeed("house", java.util.Set.of(), 10, 64, -3)));
        Criterion composite = criterion(
                "walls in the right world",
                new Guard.AllOf(List.of(
                        new Guard.BlockAt("minecraft:oak_planks", 10, 64, -3),
                        new Guard.InDimension("minecraft:overworld"))));

        assertTrue(GoalCoverage.checkProof(order, List.of(composite)).covered());
    }

    @Test
    void eachRequestedBuildingNeedsItsOwnBuildActionOnEveryPath() {
        OrderIntent order = OrderIntent.parse("build a house and a barn with a roof and a door");
        assertEquals(2, order.builds().size(), "the order names two buildings: " + order.builds());
        JsonObject houseArgs = com.google.gson.JsonParser.parseString(
                        "{\"generator\":\"{\\\"type\\\":\\\"house\\\"}\",\"parts\":[\"roof\",\"entrance\"]}")
                .getAsJsonObject();
        JsonObject barnArgs = com.google.gson.JsonParser.parseString(
                        "{\"generator\":\"{\\\"type\\\":\\\"barn\\\"}\",\"parts\":[\"roof\",\"entrance\"]}")
                .getAsJsonObject();
        QueuedStep house =
                new QueuedStep("build_structure", houseArgs, null, List.of(), GuardAction.WAIT, null, 1, List.of());
        QueuedStep barn =
                new QueuedStep("build_structure", barnArgs, null, List.of(), GuardAction.WAIT, null, 1, List.of());

        var one = GoalCoverage.checkPlan(order, plan(house));
        assertFalse(one.covered(), "one build action cannot answer a two-building order");
        assertTrue(one.describeMissing().contains("barn"), one.describeMissing());

        assertTrue(GoalCoverage.checkPlan(order, plan(house, barn)).covered(), "both buildings are planned");
        var conditionalBoth = new PlanDefinition(List.of(new PlanNode.Conditional(
                new Guard.HasItem("minecraft:oak_planks", 1),
                List.of(new PlanNode.Action(house), new PlanNode.Action(barn)),
                List.of(new PlanNode.Action(house), new PlanNode.Action(barn)))));
        assertTrue(GoalCoverage.checkPlan(order, conditionalBoth).covered(), "both arms cover both buildings");

        var conditionalSplit = new PlanDefinition(List.of(new PlanNode.Conditional(
                new Guard.HasItem("minecraft:oak_planks", 1),
                List.of(new PlanNode.Action(house)),
                List.of(new PlanNode.Action(barn)))));
        assertFalse(
                GoalCoverage.checkPlan(order, conditionalSplit).covered(),
                "splitting house and barn across exclusive arms covers neither reliably");
    }

    @Test
    void aGroundedSiteIsNotMovedByAProposalAndAWrongSiteIsRefused() {
        OrderIntent grounded = OrderIntent.parse("build a house")
                .withBuildSites(List.of(new OrderIntent.BuildNeed("house", Set.of(), 10, 64, -3)));
        OrderIntent proposedElsewhere =
                grounded.withBuildSites(List.of(new OrderIntent.BuildNeed("house", Set.of(), 20, 64, 0)));
        assertEquals(10, proposedElsewhere.builds().getFirst().x(), "the grounded site stays in place");
        assertEquals(-3, proposedElsewhere.builds().getFirst().z(), "the grounded site stays in place");

        QueuedStep moved =
                step("build_structure", "{\"generator\":\"{\\\"type\\\":\\\"house\\\"}\",\"x\":20,\"y\":64,\"z\":0}");
        var wrong = GoalCoverage.checkPlan(proposedElsewhere, plan(moved));
        assertFalse(wrong.covered(), "a proposal that moves the agreed site is refused");
        QueuedStep right =
                step("build_structure", "{\"generator\":\"{\\\"type\\\":\\\"house\\\"}\",\"x\":10,\"y\":64,\"z\":-3}");
        assertTrue(GoalCoverage.checkPlan(proposedElsewhere, plan(right)).covered(), "the agreed site passes");
    }

    @Test
    void aStagedStockFactMustContributeToTheRequestedOrder() {
        OrderIntent build = OrderIntent.parse("build a house");
        GoalStage supplies = new GoalStage("gather building logs", new Guard.HasItem("minecraft:oak_log", 4));
        GoalStage unrelated = new GoalStage("hold a diamond", new Guard.HasItem("minecraft:diamond", 1));
        PlanDefinition emptyWork = plan(step("jump", "{}"));
        assertTrue(
                GoalCoverage.checkPlan(build, emptyWork, supplies).covered(),
                "logs are valid building materials for the house order");
        var refused = GoalCoverage.checkPlan(build, emptyWork, unrelated);
        assertFalse(refused.covered(), "an unrelated diamond stage must not advance a house order");
        assertTrue(refused.describeMissing().contains("minecraft:diamond"), refused.describeMissing());

        OrderIntent gather = OrderIntent.parse("gather 4 sticks");
        GoalStage sticks = new GoalStage("have sticks", new Guard.HasItem("minecraft:stick", 4));
        assertTrue(GoalCoverage.checkPlan(gather, emptyWork, sticks).covered(), "a requested item contributes");
        assertFalse(
                GoalCoverage.checkPlan(
                                gather, emptyWork, new GoalStage("have stone", new Guard.HasItem("minecraft:stone", 4)))
                        .covered(),
                "a different item is not part of the sticks order");
    }
}
