package dev.friendai.agent.goal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class OrderIntentTest {
    private static OrderIntent.ItemNeed need(OrderIntent intent, String item) {
        return intent.items().stream()
                .filter(n -> n.item().equals(item))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void readsAGiveOrderAsAnOwnerShare() {
        OrderIntent intent = OrderIntent.parse("give me 4 oak logs");
        assertTrue(intent.recognised());
        assertEquals(1, intent.items().size());
        assertEquals(4, need(intent, "minecraft:oak_log").ownerCount());
        assertEquals(0, need(intent, "minecraft:oak_log").companionCount());
        assertFalse(intent.possession());
    }

    @Test
    void readsASetAsEveryToolForBothOfUs() {
        OrderIntent intent = OrderIntent.parse("make one stone tool set for each of us");
        assertTrue(intent.recognised());
        assertEquals(4, intent.items().size());
        for (String tool : toolIds()) {
            OrderIntent.ItemNeed need = need(intent, tool);
            assertEquals(1, need.ownerCount(), tool);
            assertEquals(1, need.companionCount(), tool);
        }
    }

    @Test
    void readsARetainedShareAndAnExplicitPossessionQuestion() {
        OrderIntent retained = OrderIntent.parse("give me two bread and keep one");
        assertEquals(1, need(retained, "minecraft:bread").ownerCount());
        assertEquals(1, need(retained, "minecraft:bread").companionCount());

        OrderIntent possession = OrderIntent.parse("do I have 3 diamonds?");
        assertTrue(possession.possession());
        assertEquals(3, need(possession, "minecraft:diamond").ownerCount());
        assertEquals(0, need(possession, "minecraft:diamond").companionCount());
    }

    @Test
    void readsABuildWithItsNamedParts() {
        OrderIntent intent = OrderIntent.parse("build a small house with a roof and a door");
        assertTrue(intent.recognised());
        assertEquals(1, intent.builds().size());
        assertEquals("house", intent.builds().getFirst().structure());
        assertTrue(intent.builds().getFirst().parts().contains("roof"));
        assertTrue(intent.builds().getFirst().parts().contains("entrance"));
    }

    @Test
    void aFreeFormOrderIsUnresolvedInsteadOfGuessed() {
        OrderIntent intent = OrderIntent.parse("make the place look nicer");
        assertFalse(intent.recognised());
        assertFalse(intent.unresolved().isEmpty());
    }

    /** A bare noun names a thing; without a verb that asks for it, the line is not an order to get it. */
    @Test
    void aLabelWithABareItemIsNotAnOrderForIt() {
        assertFalse(OrderIntent.parse("drop dirt").recognised(), "a plan's own label is not an order");
        assertFalse(OrderIntent.parse("dirt").recognised(), "a lone noun is not an order");
        assertFalse(OrderIntent.parse("tidy up the stone").recognised(), "a word that merely names a block is not one");
    }

    /** A verb is a whole word: "forget" is not "get", so its line raises no unmet-order note. */
    @Test
    void aVerbInsideAnotherWordIsNotAnOrderVerb() {
        OrderIntent intent = OrderIntent.parse("forget the diamond ore");

        assertFalse(intent.recognised());
        assertTrue(intent.unresolved().isEmpty(), intent.unresolved().toString());
    }

    @Test
    void anItemAfterAnOrderVerbIsACompanionShare() {
        OrderIntent mine = OrderIntent.parse("mine 3 stone");
        assertTrue(mine.recognised());
        assertEquals(3, need(mine, "minecraft:stone").companionCount());
        assertEquals(0, need(mine, "minecraft:stone").ownerCount());

        OrderIntent gathered = OrderIntent.parse("gather 2 oak logs");
        assertTrue(gathered.recognised());
        assertEquals(2, need(gathered, "minecraft:oak_log").companionCount());

        OrderIntent get = OrderIntent.parse("get stone");
        assertTrue(get.recognised());
        assertEquals(1, need(get, "minecraft:stone").companionCount());
    }

    private java.util.List<String> toolIds() {
        return java.util.List.of(
                "minecraft:stone_pickaxe", "minecraft:stone_axe", "minecraft:stone_shovel", "minecraft:stone_sword");
    }

    /** A recipient or a retained share describes its own action, not every item later in the line. */
    @Test
    void aMixedOrderKeepsTheRecipientWithItsOwnClause() {
        OrderIntent intent = OrderIntent.parse("give me 2 bread and mine 4 stone");

        assertEquals(2, need(intent, "minecraft:bread").ownerCount(), "the bread is a delivery");
        assertEquals(0, need(intent, "minecraft:bread").companionCount());
        assertEquals(0, need(intent, "minecraft:stone").ownerCount(), "the stone was only to be mined");
        assertEquals(4, need(intent, "minecraft:stone").companionCount());
    }

    @Test
    void aGatheringOrderThatEndsWithADeliveryKeepsTheFirstItemMined() {
        OrderIntent intent = OrderIntent.parse("mine 4 stone and bring me 2 bread");

        assertEquals(4, need(intent, "minecraft:stone").companionCount());
        assertEquals(0, need(intent, "minecraft:stone").ownerCount());
        assertEquals(2, need(intent, "minecraft:bread").ownerCount());
        assertEquals(0, need(intent, "minecraft:bread").companionCount());
    }

    @Test
    void aTrailingRetainedShareBelongsToTheItemItFollows() {
        OrderIntent intent = OrderIntent.parse("mine 3 stone and gather 4 oak logs and keep 2");

        assertEquals(0, need(intent, "minecraft:stone").ownerCount(), "the logs carry the keep, not the stone");
        assertEquals(
                2, need(intent, "minecraft:oak_log").ownerCount(), "the surplus beyond the kept share is handed over");
        assertEquals(2, need(intent, "minecraft:oak_log").companionCount());
        assertEquals(3, need(intent, "minecraft:stone").companionCount());
    }

    /** An item named in a clause that asks for no work is not promoted to a delivery by an earlier verb. */
    @Test
    void aClauseWithNoRequestOfItsOwnIsNotAnOrderForItsNoun() {
        OrderIntent intent = OrderIntent.parse("bring me 2 bread then look at the stone");

        assertEquals(1, intent.items().size(), "the stone names no work: " + intent.items());
        assertEquals(2, need(intent, "minecraft:bread").ownerCount());
    }

    /** A clause with no verb of its own continues the action before it, as in a list of deliveries. */
    @Test
    void anItemListAfterTheRecipientContinuesTheSameAction() {
        OrderIntent intent = OrderIntent.parse("give me 2 bread and 4 oak logs");

        assertEquals(2, need(intent, "minecraft:bread").ownerCount());
        assertEquals(0, need(intent, "minecraft:bread").companionCount());
        assertEquals(4, need(intent, "minecraft:oak_log").ownerCount());
        assertEquals(0, need(intent, "minecraft:oak_log").companionCount());
    }

    @Test
    void aBuildAtWorldOriginIsARealSite() {
        // A build step whose coordinates are literally 0 0 0 is a place like any other, not "no site".
        com.google.gson.JsonObject args = com.google.gson.JsonParser.parseString("{\"x\":0,\"y\":0,\"z\":0}")
                .getAsJsonObject();
        OrderIntent.BuildNeed atOrigin = OrderIntent.siteOf("house", args);
        assertTrue(atOrigin.hasSite(), "0 0 0 names a place");
        assertTrue(atOrigin.x() == 0 && atOrigin.y() == 0 && atOrigin.z() == 0);

        OrderIntent order = OrderIntent.parse("build a house");
        OrderIntent bound = order.withBuildSites(java.util.List.of(atOrigin));
        assertTrue(bound.builds().getFirst().hasSite(), "the origin site binds to the build");
        assertEquals(0, bound.builds().getFirst().x());

        // A step with no coordinates stays site-less.
        OrderIntent.BuildNeed none = OrderIntent.siteOf("house", new com.google.gson.JsonObject());
        assertFalse(none.hasSite());
    }

    @Test
    void aSavedOriginSiteRoundTrips() {
        var board = new dev.friendai.agent.goal.GoalBoard(3, 3);
        long id = board.set("build", java.util.List.of(), false, 1).value().id();
        board.linkPlan(id, 7, java.util.List.of(new OrderIntent.BuildNeed("house", java.util.Set.of(), 0, 0, 0)));
        String saved = dev.friendai.agent.goal.GoalSave.encode(board);
        var decoded = dev.friendai.agent.goal.GoalSave.decode(saved, 3, 3).orElseThrow();
        assertTrue(
                decoded.find(id).orElseThrow().sites().getFirst().hasSite(),
                "a site at the origin survives a save and reload");
    }
}
